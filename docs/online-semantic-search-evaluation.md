# Online A/B evaluation for semantic search

This is a temporary experiment layered on top of the Phase 0-5 roadmap. It does not add a phase,
change ranking while the experiment is running, switch the global search mode, or complete the
Phase 2 rollout automatically.

## Runtime flow

1. BE creates one stable `experiment_key` for an invoice/draft and sends it in every `MatchRequest`.
2. Matching Engine checks the feature flag and company allowlist, then hashes
   `experimentId|sourceId|companyId|experimentKey` for an invoice-sticky 50/50 assignment.
3. `CONTROL` serves legacy retrieval. `TREATMENT` serves full Phase 3 hybrid retrieval.
4. If the hybrid index/read alias is not ready or hybrid search fails, the request serves legacy and
   records `TREATMENT_FALLBACK`; it remains in the treatment group for intent-to-treat analysis.
5. Each unique description receives an `evaluation_exposure_id`. Non-exact rows with at least one
   candidate also receive `evaluation_required=true`.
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

The application refuses to start an enabled experiment without an experiment ID, allowlist, salt,
HMAC key, or a valid treatment percentage. Set `MATERIAL_SEARCH_EVALUATION_KILL_SWITCH=true` to stop
new assignment immediately without changing the normal global search mode. Keep the same HMAC key
configured until all already-issued exposures have submitted their post-commit feedback.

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

Raw query, company, user, invoice, item and MaterialGoods identifiers are never logged. They are
HMAC-SHA256 hashed with `MATERIAL_SEARCH_EVALUATION_HASH_KEY`; caller-provided feedback event IDs are
also HMAC-hashed before logging while retaining deterministic deduplication. Prometheus labels contain only the
experiment, variant, outcome, rating, rank bucket and fallback category.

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
used in the primary metric.
