# Online A/B evaluation for semantic search

> Checked against the working tree on 2026-10-14. See [current configuration and evidence](README.md).

This is a temporary experiment layered on top of the Phase 0-5 roadmap. It does not add a phase,
change ranking while the experiment is running, switch the global search mode, or complete the
Phase 2 rollout automatically.

## Runtime flow

1. BE creates one stable `experiment_key` for an invoice/draft and sends it in every `MatchRequest`.
2. Matching Engine checks the feature flag, kill switch, source, company allowlist and experiment
   key. Assignment uses SHA-256 of `hashSalt|experimentId|sourceId|companyId|experimentKey`, with
   10,000 buckets and a configurable treatment percentage (50% by default). HMAC-SHA256 is used
   separately for privacy-safe event identifiers, not for assignment bucketing.
3. `CONTROL` serves legacy retrieval. `TREATMENT` serves full Phase 3 hybrid retrieval.
4. Before recording any exposure, the gRPC service checks hybrid readiness for eligible requests.
   If the read alias is absent or the readiness check fails, assignment is discarded and the request
   follows the normal global mode without evaluation fields. After that check, a treatment hybrid
   failure falls back to legacy for the request; an empty hybrid result falls back only for that
   description. These exposed rows record `TREATMENT_FALLBACK` and remain treatment for intent-to-treat
   analysis. Runtime readiness checks alias existence only, not full coverage or the watermark file.
5. Each unique raw description within one eligible `Match` call receives an `evaluation_exposure_id`.
   Duplicate descriptions in the same call share the result/exposure; another call creates new
   exposures even with the same experiment key. Non-exact results with at least one candidate also
   receive `evaluation_required=true`.
6. FE requires `CORRECT` or `INCORRECT` before saving an eligible row. `INCORRECT` must open the
   candidate/manual selection flow. Both variants must use the same UI.
7. Only after the invoice transaction commits successfully, BE calls `SubmitFeedback` with the
   exposure ID, a stable feedback event ID, rating, final selected ID and presented candidate IDs.
   Retry up to three times; telemetry failure must not roll back the committed invoice.
8. Matching Engine writes the same privacy-safe JSON event to stdout and the rolling JSONL file.

BE and FE are not contained in this repository. Steps 1, 6 and the post-commit delivery in step 7
remain external integration work.

## Configuration

The experiment is disabled by default. Enable it only after `material-goods-read-v1` is READY and a
small internal smoke test has passed.

```powershell
$env:MATERIAL_SEARCH_EVALUATION_ENABLED='true'
$env:MATERIAL_SEARCH_EVALUATION_KILL_SWITCH='false'
$env:MATERIAL_SEARCH_EVALUATION_EXPERIMENT_ID='semantic-online-v1'
$env:MATERIAL_SEARCH_EVALUATION_COMPANY_ALLOWLIST='<company-uuid-1>,<company-uuid-2>'
$env:MATERIAL_SEARCH_EVALUATION_TREATMENT_PERCENT='50'
$env:MATERIAL_SEARCH_EVALUATION_HASH_SALT='<stable-assignment-salt>'
$env:MATERIAL_SEARCH_EVALUATION_HASH_KEY='<secret-hmac-key>'
```

The application validates an active experiment (`enabled=true`, `kill-switch=false`) at startup.
It requires a non-empty experiment ID, allowlist, salt and HMAC key, a treatment percentage in
`0..100`, and search, embedding, attributes and reranker all enabled. The global mode need not be
`HYBRID`; assignment selects the serving pipeline for eligible requests independently.

Set `MATERIAL_SEARCH_EVALUATION_KILL_SWITCH=true` and apply the configuration to stop new assignment
without changing the normal global search mode. Environment changes are not hot-reloaded by this
code; a process restart is normally required. Keep the same HMAC key until already-issued exposures
have submitted their feedback. `recordFeedback` does not require the experiment to remain active.

Exposure context and feedback event deduplication are in-memory Guava caches, not durable/shared
storage. They expire after the configured retention (default 30 days) and are size-bounded by
`MATERIAL_SEARCH_EVALUATION_CACHE_SIZE` (default 1,000,000 exposures, twice as many dedup entries).
Restart, eviction or routing feedback to another instance can lose context: feedback is still
logged with variant `UNKNOWN`. The report joins it to the exposure by ID when both events are
available. Preserve exposure logs and plan feedback routing/restarts before scaling the experiment.

Candidate-list mismatch is checked against the in-memory context when feedback arrives. The report
uses the emitted `candidateMismatch` flag; it does not rebuild that check from exposure candidates.
Losing context therefore also weakens candidate-list validation, even if log joining recovers the
assigned variant. Validate this case before treating a multi-instance/restarted experiment as reliable.

## Contract additions

- `MatchRequest.experiment_key`
- `InvoiceMatchingResult.evaluation_exposure_id`
- `InvoiceMatchingResult.evaluation_required`
- `MappingFeedbackRequest.evaluation_exposure_id`
- `MappingFeedbackRequest.feedback_event_id`
- `MappingFeedbackRequest.top1_rating`: `CORRECT` or `INCORRECT`

All fields are additive and optional. Old protobuf clients continue to work and requests outside the
experiment retain the configured `LEGACY`, `SHADOW` or `HYBRID` behavior. The variant is deliberately
not returned to clients.

## Logs and privacy

Events are written as one JSON object per line to stdout and
`logs/material-search-evaluation.jsonl`. Files roll daily or at 100 MB, retain 30 days and have a
3 GB total cap. Reports deduplicate the stdout/file copies by `eventId`.

In these evaluation JSON events, raw query, company, user, invoice, item and MaterialGoods identifiers are never logged. They are
HMAC-SHA256 hashed with `MATERIAL_SEARCH_EVALUATION_HASH_KEY`; caller-provided feedback event IDs are
also HMAC-hashed before logging while retaining deterministic deduplication. Prometheus labels contain only the
experiment, variant, outcome, rating, rank bucket and fallback category.

This privacy statement does not describe SQL history storage: `SubmitFeedback` separately attempts
to persist raw input and business identifiers in `MaterialGoodsMappingHistory`. Evaluation logging
is attempted first. If it succeeds but SQL persistence fails, the RPC still returns `success=true`
and records `history_failure`; success is not proof that both stores were written. Feedback event
deduplication does not make SQL history persistence idempotent across retries.

## Report and decision

```powershell
.\benchmark\scripts\evaluate-online-experiment.ps1 `
  -InputPath '.\logs\material-search-evaluation*.jsonl*' `
  -OutputPath '.\target\online-evaluation-report.json'
```

The primary analysis is intent-to-treat and excludes exact queries. The report requires at least 14
days, 1,000 confirmed non-exact lines and 100 invoices per variant. A pass requires Top-1 acceptance
uplift of at least 3 percentage points with a clustered-bootstrap 95% lower bound above zero, Top-5
delta no worse than -1 point, zero exact regressions, treatment fallback at most 2%, and Matching
Engine p95 at most 500 ms. Insufficient evidence is `INCONCLUSIVE`; a pass is evidence for a later
rollout decision only. Rows missing an invoice hash or mandatory rating, and rows whose presented
candidate list does not match the exposure, are reported as instrumentation exclusions and are not
used in the primary metric. Top-1 acceptance is measured by `selectedRank=1`; explicit
`CORRECT`/`INCORRECT` is reported separately and required for primary-analysis eligibility. The
1,000 confirmed lines and 100 invoices minimums apply to each variant, not the experiment total.
