# Habit matching rollout

## Data flow

- BE invoice save and feedback History insert use the same routed SQL Server database and transaction. No outbox is needed. The Engine polls History and updates Current and Memory in that database; ES/catalog CDC is not in the feedback path.
- CompanyID and the routed database scope every read and write. A user can belong to multiple companies. User evidence takes priority; company evidence needs two distinct users.
- Only explicit SELECT, CHANGE or CONFIRM writes positive evidence. Top-1 is not auto-accepted. DELETE events from invoice or line deletion reverse the previous evidence.
- Online evaluation telemetry is best-effort after commit. With BE as the history source, the Engine feedback RPC must be telemetry-only.

## Deployment

1. Build the core-model repository. BE resolves com.core:model:1.0 but that repository builds com.example:core-model:0.0.1-SNAPSHOT. Publish or locally install the *plain* core-model JAR under BE's coordinate before compiling and deploying BE. Deploy the matching FE with BE so detail metadata reaches invoice save.
2. Back up and run infra/sql/material-matching-habit.sql manually on **each physical business database** used by both BE and Engine routing (e.g. EB99_GR1 and EB99_GR2). BE's default-route Liquibase is deliberately not used. Check existing History column types before enabling writes.
3. Flags are off by default. Enable MATERIAL_HABIT_FEEDBACK_ENABLED on BE and MATERIAL_HABIT_FEEDBACK_SOURCE_BE on Engine together. Verify History inserts and invoice rollback. Then enable MATERIAL_HABIT_WORKER_ENABLED and check pending events drain and edits/deletions reverse old evidence. Engine production config must explicitly list the physical DBs and their routing keys under material-matching.cdc.normalizer.sources; without that mapping, the enabled worker refuses to start.
4. Enable MATERIAL_HABIT_SHADOW_ENABLED to compare without changing responses. Finally enable MATERIAL_HABIT_SERVE_ENABLED for controlled traffic. Evaluation control traffic remains on the baseline.

Engine's material-matching.habit properties also define poll-delay-ms (default 1000), boost limits and maximum-gap. QueryKey is the SHA-256 hex of the *entire* lexical key, version 1; readable normalized input is retained separately in History.

## Verification and rollback

On each routed database, check pending History rows (FeedbackEventID is not null, ProcessedAt is null), Current rows per invoice line, and Memory positive/negative counts for manual choice, changed choice, removed line and deleted invoice. Disable serve first for immediate rollback, then shadow/worker, then BE feedback if needed. Preserve History and Current for a later re-enable.

This first slice only captures explicit SAInvoice decisions. It does not include historical backfill, partner scope, decay or learning-to-rank. Verify the migration and transaction/routing behavior on a real SQL Server before production; the H2 ranking tests do not cover SQL Server locking or MERGE.
