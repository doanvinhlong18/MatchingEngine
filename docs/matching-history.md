# Matching history for the thesis

Run the Engine from branch `do-an` with Spring profiles `dev,do-an`. History is
enabled by `material-matching.search.adaptive.history-log-enabled` in the thesis
profile; other profiles leave it disabled. No Python rebuild or reindex is needed.
Restart the Engine after pulling these changes.

The output is `logs/material-adaptive-history.jsonl`, or the directory specified
by `MATCH_LATENCY_LOG_DIR`. Every event is one JSON line with a UTC `timestamp`,
`runId`, `requestId` and `eventType`. Rotation uses 100 MB files, gzip archives,
14 days and a 4 GB cap. Existing latency traces and benchmark artifacts are kept.

## Reading one query's history

Join events by `requestId` and `queryId` (`q0`, `q1`, etc.). A query index refers to
the unique descriptions in a gRPC request. `GRPC_RESULT.inputPositions` records
all positions in the original request, so duplicate invoice descriptions do not
inflate the number of model calls.

| Event | Contents |
| --- | --- |
| `MMBERT_HTTP_ATTEMPT` | The actual JSON payload, including ordered candidate IDs/names/units, chunk index, remaining budget, model ID and checkpoint hash. This proves an HTTP attempt, not completed inference. |
| `MMBERT_HTTP_RESPONSE` | HTTP status, elapsed HTTP time and query IDs in the chunk. HTTP 200 still requires response validation. |
| `ADAPTIVE_QUERY` | Original/normalized query, source/company/routing, BM25 and E5 Top-20, RRF Top-20 before attribute adjustment, adjusted baseline Top-20 and the exact ordered Top-5 given to the gate/model. Includes attribute conflicts/penalties, gate features/reason/policy, model decision, logits, probabilities and failure reason. |
| `GRPC_RESULT` | The actual response assembled after fallback and habit ranking: matched material rows, alternatives, status, confidence, duplicate positions and fallback reason. |
| `GRPC_ERROR` | Query and exception type if the request fails before returning results. Error text, SQL and credentials are omitted. |

`model.selectedIndex` is zero-based and maps to `shortlistTop5` in its original
order. `model.adaptiveOutputRanking` may have a different order after model
selection. It is diagnostic ranking, not proof that a candidate was returned:
`MODEL_NONE` and `MODEL_REVIEW` can retain diagnostic candidates while the actual
`GRPC_RESULT.matched` is null. Timeout is recorded as a failure, never as `NONE`.

Candidate totals are stored separately from the Top-20 diagnostic limit. Logging
does not repeat retrieval/inference, cache predictions or change gate thresholds.
There are no correctness labels in this file: a human-reviewed target is still
needed to decide whether baseline or mmBERT was correct. Product text is written
to this local file for debugging; `logs/` is ignored by Git.

Watch new records from PowerShell:

```powershell
Get-Content .\logs\material-adaptive-history.jsonl -Tail 5 -Wait
```

To temporarily disable history, set `MATERIAL_DO_AN_HISTORY_LOG_ENABLED=false`
before restarting the Engine. The existing latency/route trace remains available.
