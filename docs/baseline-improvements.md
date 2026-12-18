# Baseline identity checks on branch do-an

These changes are enabled in Spring profile `do-an`. Run with `dev,do-an` and
restart the Engine. The current Elasticsearch mapping and E5 passage text are
unchanged, so no reindex is required. The mmBERT checkpoint is unchanged.

## Runtime behavior

- Attribute extraction preserves interleaved model IDs (`CPR6EA-9`, `GTZ6V`,
  `6201LLU/2AS`, `WTZ5S-E`), and separates a leading invoice code from the
  following Vietnamese word. Weights/volumes, dimensions and electrical units
  are not treated as model IDs.
- Explicit tyre sizes and dimension tuples are recorded separately. A known
  contradiction on both sides is a conflict; missing information is not.
  Unqualified two-number tuples can be pack counts and are not hard rejected.
- Explicit product families distinguish bearings from ballpoint pens, tyres
  from notebooks, and batteries/spark plugs/brake pads from stationery.
- With `adaptive.model-code-retrieval-enabled`, lexical retrieval adds literal
  model-code/name clauses using existing fields. An unconflicted candidate with
  the same model is promoted within the retrieved union before the final Top-5.
  Original RRF scores remain available. This can produce non-monotonic RRF scores;
  the entropy fast path rejects such distributions rather than inventing scores.
- With `adaptive.require-retrieval-evidence`, a non-exact entropy fast path also
  requires BM25/E5 Top-1 agreement and a literal name anchor. A query consisting
  entirely of a model code can instead use a matching model as its identity.
  If the query has a model ID, the top candidate must match it. A globally
  verified unique literal exact remains a fast path. The effective gate version
  has suffix `+identity-guard.v1`.
- With `adaptive.reject-unsafe-model-fallback`, an inference failure or an
  insufficient shortlist goes to review/abstention instead of automatic Top-1.
  The existing gRPC `UNMATCHED` response is used; no proto changes are needed.

All three switches default to false outside the thesis overlay. The extractor
fixes themselves are shared source on branch `do-an`; no company branch or
checkout was modified. Existing user changes in the checkout are preserved.

## Labels and verification

For historical invoices that already have an explicit sales-voucher line link,
use `scripts/export-historical-invoice-matching.ps1` instead of entering new labels
from model predictions. It takes `SABillDetail.Description` as the query and
`SAInvoiceDetail.MaterialGoodsID` as the stored historical reference, with
inconsistency flags and posted/unposted separation. See
[historical-invoice-matching.md](historical-invoice-matching.md). These stored UAT
choices still require independent validation before being called ground truth.

No new T/H calibration is claimed. The frozen synthetic policy remains T=0.05,
H=0.74 with additional deterministic identity guards. A lower fast-path count is
a routing change, not an accuracy measurement. Additional calls to mmBERT can
increase CPU latency and deadline failures; failed hard queries now abstain.

`scripts/prepare_baseline_review.py` freezes a history file, deduplicates text
within source/company, and exports `review.csv`, `catalog.csv`, `queries.json`
and hashes. All gold columns start empty. `SELECT` needs an internal target ID;
`NONE` means the entire scoped catalog has no suitable item; `UNDETERMINED`
remains outside the metrics. A target outside the retrieved Top-5 is valid.

After human review, compute the historical branch Recall@1/5/20 and historical
baseline/model/gRPC decisions with:

```powershell
python scripts/prepare_baseline_review.py --history <frozen-history.jsonl> --catalog <catalog-snapshot.json> --labels <review.csv>
```

These are historical measurements, not a fresh evaluation of the changed
retrieval clauses. Keep dev and held-out invoice/query groups separate before
selecting T/H or reporting accuracy for the changed baseline.

To also score the newly captured baseline report, append
`--baseline-report <live-baseline-final.json>` to that command. It validates
query mapping and uses the same human-reviewed targets. It does not invent a
new mmBERT or final gRPC prediction.

`BaselineHistoryReplayTest` is an opt-in counterfactual check on saved Top-20
pools. It uses the runtime attribute/gate/ordering code, does not query SQL/ES
or run mmBERT, and deliberately leaves accuracy null. It cannot quantify the
effect of new lexical clauses, candidates outside the captured pool or new
end-to-end latency. Use a new output path for each replay:

```powershell
mvn.cmd -q "-Dtest=BaselineHistoryReplayTest" "-Dreview.history=<frozen-history.jsonl>" "-Dreview.output=<new-report.json>" test
```

`BaselineCompanyReplayTest` performs real E5 local ONNX + Elasticsearch retrieval,
attribute checks and gate routing on an existing local read alias. It captures
BM25/E5/RRF evidence and new Top-5 without invoking SQL, mmBERT, alias updates or
index writes. Its no-inference result must not be presented as a model decision
or end-to-end latency measurement.

```powershell
mvn.cmd -q "-Dtest=BaselineCompanyReplayTest" "-Dbaseline.queries=<queries.json>" "-Dbaseline.output=<new-report.json>" test
```
