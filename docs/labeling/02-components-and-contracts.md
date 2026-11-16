# 02 — Thành phần, chức năng và input/output contracts

Ngày lập: **19/10/2026**. Schemas/CLI dưới đây là **target contract**, chưa có sẵn trong EntityMatchingLab. Mọi ví dụ là dữ liệu giả; ví dụ ID viết ngắn chỉ là opaque IDs minh họa, không thay contract UUID của record nguồn.

## 1. Component map

| ID / phần | Chức năng | Input | Output | Quyền/trách nhiệm bị giới hạn |
|---|---|---|---|---|
| C0 Policy/config registry | Validate policy, rule/prompt/quality versions và approved status | Configs được domain/data/audit owner duyệt | Validated run config + hashes | Không tự approve provisional policy |
| C1 Data adapter | Map nguồn sang immutable record views, source evidence, scope/split | Phase 01 snapshot và source/header manifests | Record views, attributes, evidence, errors | Không suy identity, không silently default tenant |
| C2 Candidate adapter | Nhập/đóng băng pair candidates, loại self/duplicate/forbidden pairs | Record views + lexical candidate output + policy | Candidate manifest + pair bundles | Không gán nhãn từ ranks/score hoặc không-retrieved |
| C3 Evidence profiler | Đối chiếu thuộc tính, kiểm tra raw spans và derivations | Pair bundle + resolved record views + policy | Attribute relations + sufficient/missing/conflict keys | Extraction uncertainty không được nâng thành observed fact |
| C4 Proposers | Rules và optional LLM đề xuất judgment có evidence | Pair/profile + policy + producer config | LabelProposal hoặc CallFailure | Không đặt verified/release eligibility |
| C5 Verifier/probes | V0–V4 input/evidence/policy/agreement/consistency gates | Bundle + proposal + raw evidence + enabled probes | VerificationResult + reasons | Không sửa proposal cũ; failure không tự đảo nhãn |
| C6 Orchestrator/journal | Order calls/gates, budgets, retries, revisions và replay | RunConfig + pair stream + component events | Append-only journal + current-state projection | Single writer pilot; không bảo đảm exactly-once external calls |
| C7 Review/adjudication | Blind task export, strict review import và bất đồng | Needs-review items hoặc frozen audit samples | ReviewDecision, Adjudication, human revisions | Reviewer có thể unknown; LLM không là reviewer identity |
| C8 Quality evaluator | Freeze pools, calibration/sample, weighted report và V5 | Accepted revisions + audit config + reviews | AuditPool/Sample/QualityReport/GateDecision | Không tuning bằng final audit, không loại lỗi khỏi pool cũ |
| C9 Release exporter | Reconcile, select revisions và publish output immutable | Current revisions + quality gate + export config | LabelRelease hoặc HOLD report | Không phát hành weak labels chưa đạt gate; không overwrite raw/release |

Luồng runtime: C6 gọi V0 của C5 trước C3/C4; C5 kiểm chứng cả rules lẫn LLM. C8 đánh giá **pool đóng băng**, không chỉ các cặp C7 chủ động chọn vì khó.

## 2. Quy ước chung

- Schemas strict và versioned; trường lạ bị từ chối ở contract boundary. Không coercion IDs/numbers/bools; `unknown` có `label=null`, không `0`.
- Records giữ `record_id` UUID theo source/scope/row namespace hiện tại. Các ID khác là nonempty opaque IDs tạo bằng thuật toán/version đã khóa trong manifest.
- `pair_id` ổn định theo `(task_type, scope_id, sorted(left_record_id,right_record_id))` cho pilot đối xứng; không chứa outcome. `pair_context_id` thêm candidate run + record-view references. Không reuse context khi snapshot/policy/input thay đổi.
- `record_view_id` xác định content version của record trong snapshot, không phải identity entity. Một record có thể có views khác nhau ở snapshots khác nhau.
- Content hashes dùng SHA-256 trên canonical UTF-8 JSON theo serialization version đã khóa: sort object keys, không thay đổi raw string, cấm NaN/Infinity và giữ kiểu số theo schema. Runtime timestamps/call IDs tách khỏi logical content hash.
- Timestamps dùng UTC ISO-8601. Offset evidence là Unicode code points, half-open `[start,end)` trên **raw field nguyên bản**, không phải UTF-16 offsets hoặc normalized text.
- `schema_version`, policy/config/producer versions và input hashes đi cùng output. Khi references/hash sai thì fail validation, không fallback sang dữ liệu mới nhất.
- Contract từ chối self-pairs; mọi cặp pilot cùng scope và split. Group/split heuristic không phải ground-truth identity.

## 3. Business input và canonical data

### 3.1 Input nguồn

| Nguồn | Field | Mapping/điều kiện |
|---|---|---|
| Dòng VTHH | `id` | `source_row_id` không rỗng; không trim/case-fold ID |
| Dòng VTHH | `saBillTaxID` | Join header phục vụ scope/provenance, không làm identity feature |
| Dòng VTHH | `description` | Raw name không rỗng, giữ nguyên |
| Dòng VTHH | `unitName` | Raw unit có thể null; không suy pack count từ transaction unit |
| Header | `id`, `companyID` | Header key unique, many-to-one join; map company vào `scope_id` |
| Config | source/namespace/version | Không tự suy source từ file basename |
| Data preparation | lineage/group/split | Versioned assignment trước natural labeling/calibration/audit |

Source root schema/file lỗi fail batch; row lỗi vào disposition/quarantine; missing scope không đưa vào candidates. Full headers và restricted locators lưu riêng khỏi prompt/export curated.

### 3.2 CanonicalRecordView

| Field | Kiểu / bắt buộc | Ý nghĩa |
|---|---|---|
| `record_view_id`, `snapshot_id` | ID / có | Immutable version và snapshot chứa nó |
| `record_id` | UUID / có | Ánh xạ trực tiếp từ `CanonicalEntity.entity_id` hiện tại |
| `source_id`, `source_row_id`, `scope_id` | string / có | Provenance và scope, không là nhãn |
| `raw.name` | nonblank string / có | Nguồn hiển thị/evidence |
| `raw.unit_name` | string hoặc null / có | Missing được giữ null |
| `normalized` | object hoặc null / có | Optional semantic/lexical views với normalizer version |
| `attributes` | list / có, được rỗng | AttributeObservation theo mục dưới |
| `group_id`, `split` | ID; enum / có cho pilot tự nhiên | `development/calibration/final_audit`; không giả như split đã tồn tại |
| `content_hash`, `provenance_ref` | hash; restricted ref / có | Kiểm tra input bất biến và truy vết; provenance_ref không vào prompt |

`AttributeObservation`: `attribute_id`, `record_view_id`, `key`, `value`, `unit`, `status`, `extractor_version`, `evidence_ids`, `derivation_rule_id` nullable. Status: `observed/derived/missing/ambiguous`; missing có value null, các status còn lại không được giả evidence rỗng cho một fact xác định. Ambiguous có alternatives hoặc explanation nhưng không được dùng như observed để auto-decide.

`SourceEvidence`: `evidence_id`, `record_view_id`, `field_path`, `quote`, `span_start`, `span_end`, `content_hash`. Nếu không có offsets, quote phải locate duy nhất trong raw field mới dùng tự động; không xác định được vị trí thì giữ ambiguous. Derived attributes link về source evidence và approved derivation, không tạo quote mới giả như raw.

### 3.3 IdentityPolicy

Required fields: `policy_version_id`, `schema_version`, `task_type`, `identity_level`, `domain_group`, `approval_status`, `approved_by`, `config_hash`, `minimal_sufficient_sets`, `decisive_conflicts`, `allowed_equivalences`, `missingness_policy`, `scope_policy`.

- Pilot task là `identity_matching`; policy phải approved trước natural run.
- Minimal sets là điều kiện có ngữ nghĩa, gồm namespace/code reliability và context khi cần; không chỉ là đếm số thuộc tính trùng.
- Không auto-match khi một minimal set đủ nhưng còn decisive conflict chưa được giải thích theo policy.
- Sửa policy tạo version mới; old proposals/reviews vẫn tham chiếu policy cũ, không silent relabel.

## 4. Pair input và evidence profile

### 4.1 PairBundle — input trực tiếp của labeler

| Field | Kiểu / bắt buộc | Constraint |
|---|---|---|
| `schema_version` | literal `pair.v1` / có | Không nhận schema khác nếu chưa có adapter |
| `pair_context_id`, `pair_id`, `candidate_run_id` | IDs / có | Unique context trong candidate run |
| `snapshot_id`, `policy_version_id`, `scope_id` | IDs / có | Khớp candidate manifest và hai record views |
| `split` | enum / có | Hai phía phải cùng partition được phép |
| `left_record_id`, `right_record_id` | UUID / có | Không bằng nhau; ordering canonical |
| `left_view_id`, `right_view_id` | IDs / có | Đúng versions của records trong snapshot |
| `retrieval` | list / có | Query/result record IDs, method/version/rank/score; giữ direction gốc sau pair dedup; score nullable, không là evidence nhãn |
| `label`, `label_source` | null / có tại handoff | Candidate exporter không được tự điền nhãn |

Ví dụ giả, UUID nguồn giữ đúng dạng; view/run IDs là aliases minh họa:

```json
{
  "schema_version": "pair.v1",
  "pair_context_id": "context-demo-01",
  "pair_id": "pair-demo-01",
  "candidate_run_id": "candidates-demo-01",
  "snapshot_id": "snapshot-demo-01",
  "policy_version_id": "pen.sku.demo.v1",
  "scope_id": "scope-demo",
  "split": "development",
  "left_record_id": "00000000-0000-5000-8000-000000000001",
  "right_record_id": "00000000-0000-5000-8000-000000000002",
  "left_view_id": "view-demo-a",
  "right_view_id": "view-demo-b",
  "retrieval": [{"method": "bm25", "version": "lexical-demo.v1", "rank": 1, "score": 8.2, "query_record_id": "00000000-0000-5000-8000-000000000001", "candidate_record_id": "00000000-0000-5000-8000-000000000002"}],
  "label": null,
  "label_source": null
}
```

Input resolver load raw/attributes/evidence từ snapshot bằng references; không để LLM tự fetch thêm nguồn không được phép.

### 4.2 EvidenceProfile — output C3, input C4/C5

Required: `profile_id`, `pair_context_id`, `policy_version_id`, `profiler_version`, `relations`, `satisfied_identity_sets`, `missing_keys`, `decisive_conflicts`, `ambiguities`, `evidence_ids`, `input_hash`.

Mỗi relation có `attribute_key`, `left_attribute_id/right_attribute_id` nullable, `relation=equal/compatible/conflict/missing/ambiguous`, `rule_id`, `evidence_ids` và explanation ngắn. `satisfied_identity_sets` là kết quả kiểm tra policy, không là ground truth và không bỏ qua unresolved conflicts.

Ví dụ: hai raw descriptions cùng model nhưng bên B thiếu pack/color. Nếu policy yêu cầu thông tin đó và không có alternative sufficient set, profile ghi missing và proposer phải abstain. Không lấy similarity cao để điền thuộc tính thiếu.

## 5. Proposal, provider boundary và verification

### 5.1 LabelProposal — output C4

| Field | Bắt buộc | Ý nghĩa |
|---|---|---|
| `proposal_id`, `labeling_item_id`, `pair_context_id` | Có | Proposal cụ thể của item/run/context |
| `schema_version`, `producer_kind`, `producer_version` | Có | `proposal.v1`; kind `rule/llm` |
| `judgment`, `label` | Có | `match/1`, `non_match/0`, `unknown/null`; cross-field check |
| `evidence_refs` | Có, có thể rỗng chỉ với unknown | Mỗi ref gồm evidence ID, side, attribute key và vai trò support/conflict |
| `sufficient_set_ids`, `missing_keys`, `reason_codes` | Có | Không chỉ prose/confidence |
| `policy_version_id`, `input_hash` | Có | Khớp frozen context |
| `rule_ids` hoặc `model_id/prompt_version/call_id` | Theo producer | Truy nguyên cách sinh |
| `confidence`, `rationale` | Optional | Confidence chỉ metadata; rationale ngắn không phải hidden reasoning |

Ví dụ unknown hợp lệ khi evidence hai phía chưa đủ:

```json
{
  "schema_version": "proposal.v1",
  "proposal_id": "proposal-demo-01",
  "labeling_item_id": "item-demo-01",
  "pair_context_id": "context-demo-01",
  "producer_kind": "rule",
  "producer_version": "rules.demo.v1",
  "rule_ids": ["identity_sufficiency.demo.v1"],
  "policy_version_id": "pen.sku.demo.v1",
  "input_hash": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
  "judgment": "unknown",
  "label": null,
  "evidence_refs": [],
  "sufficient_set_ids": [],
  "missing_keys": ["color", "pack_count"],
  "reason_codes": ["INSUFFICIENT_IDENTITY_EVIDENCE"]
}
```

### 5.2 LLMRequest / LLMResponse / CallFailure

- **Request:** call ID, producer config, approved policy excerpt, left/right allowed product fields, evidence aliases và output schema. `scope_id`, company/invoice IDs, retrieval score, contact/price và restricted provenance không vào prompt mặc định.
- **Response boundary:** chỉ judgment, evidence aliases, sufficient/missing/conflict keys và short rationale. Gateway gắn trusted run/policy/producer metadata; không nhận `verified` hoặc `release` instruction từ model.
- **Failure:** call ID, typed error (`TIMEOUT/PROVIDER_ERROR/INVALID_RESPONSE/BUDGET_EXHAUSTED/CALL_OUTCOME_UNKNOWN`), retryable flag và usage đã biết. Không có fallback binary label.
- Attempts được ghi trước khi gọi; mỗi retry dùng call ID mới và trừ budget. Crash sau request nhưng chưa biết response không bảo đảm exactly-once: ghi uncertain outcome, reconcile/hold hoặc retry có phê duyệt và tính worst-case budget, không tự coi call chưa xảy ra.

Tên hàng là untrusted data. Model output có quote thật vẫn phải qua evidence và policy verification.

### 5.3 VerificationResult — output C5

Required: `verification_id`, `proposal_id`, `labeling_item_id`, `verifier_version`, `input_hash`, `gate_results`, `outcome`, `reason_codes`, `evidence_ids`, `probe_observation_ids`.

| Phần | Quy tắc |
|---|---|
| `gate_results` | Mỗi gate có ID V0–V4, `pass/fail/not_applicable`, checker version và typed reasons |
| `outcome` | `accept_weak/needs_review/reject_proposal`; input-blocked do V0 được lưu processing event trước proposal |
| Not applicable | Chỉ khi policy/run config cho phép, kèm lý do; không dùng để che lỗi/missing required evidence |
| `accept_weak` | Judgment binary và tất cả gates bắt buộc pass; chưa được đặt verified |
| `needs_review` | Insufficient/ambiguous/disagreement/unknown hoặc suspicious probe; không sửa thành opposite label |
| `reject_proposal` | Sai schema/evidence/references hoặc producer violation; retry có giới hạn rồi technical-failure hoặc human review theo policy |

V0 chạy trước generation; VerificationResult sau proposal tham chiếu lại V0 result của context. Không tạo proposal giả để mô tả input-blocked.

ProbeObservation giữ parent context/proposal, operator/version, input variant hash, expected behavioral relation, observed judgment và pass/fail. Không tự coi probe views là nhãn tự nhiên mới.

## 6. Review, revisions và item dispositions

### 6.1 Review contracts

| Object | Input fields quan trọng | Output/constraints |
|---|---|---|
| ReviewRound/Task | item/context, expected current revision, purpose `case_review/calibration/final_audit`, policy, blind raw/evidence view hash | Task IDs, allowed reviewer identities; blind package không có proposal/score |
| ReviewDecision | task/round ID, reviewer ID, judgment, evidence/missing keys, reasons, submitted version | Immutable event; stale import hoặc cùng reviewer giả làm độc lập bị chặn |
| Adjudication | round + submitted decision IDs, adjudicator ID, resolved judgment hoặc unknown | Chỉ chốt khi theo guideline; giữ inputs; chưa đủ thông tin vẫn unknown |
| LabelRevision | item ID, revision number, judgment/label, workflow status, processing disposition, source references | Có đúng một current revision; human result trỏ review/adjudication, weak trỏ passed verification |

Case review có thể có một reviewer nếu protocol cho phép nhưng phải ghi đúng; independent double-review audit dùng hai reviewer thực sự. Review decisions/revisions cũ không bị overwrite.

### 6.2 Ba trục không được gộp

- **Judgment:** `match/non_match/unknown` và binary label tương ứng.
- **Workflow:** `proposed/accepted_weak/needs_review/verified/rejected`; rejected mô tả proposal bị bác, không xác định identity.
- **Current item disposition:** `accepted_weak_binary/verified_binary/unresolved/blocked_input/technical_failure`. Mỗi input item có một disposition tại một checkpoint.

`verified + unknown` thuộc unresolved. Review correction tạo revision mới, không sửa frozen pool member. Item accepted weak chưa V5 pass vẫn chỉ là nội bộ.

## 7. Audit và quality gate I/O

### 7.1 AuditPool → AuditSample → QualityReport

| Object | Required input/output |
|---|---|
| AuditPool | pool ID, labeling run ID, purpose/partition, freeze event sequence, immutable member `(item_id,label_revision_id)` list, population hash/counts và strata definition |
| AuditPlan | pool ID, approved acceptance-policy hash, targets theo class, confidence level, sampling/interval method, strata quotas và budget |
| AuditSample | plan/pool-member IDs, stratum key, selection probability, random seed/version và linked review round; sample không hoàn lại |
| QualityReport | population/sample/decision hashes, weighted correctness per proposed class, unresolved fraction, CI/lower bound theo design, coverage, costs, failure strata và missing-data status |
| GateDecision | report/config hashes, `pass/fail/not_evaluated`, release-eligible classes/strata và reasons; không tự lấy confidence LLM làm correctness |

Ví dụ quality config **chưa đủ để release**, vì targets chưa được audit owner duyệt:

```json
{
  "schema_version": "quality.v1",
  "approval_status": "draft",
  "precision_lower_bound_targets": {"match": null, "non_match": null},
  "confidence_level": 0.95,
  "sampling_method": "stratified_without_replacement",
  "interval_method": null,
  "unresolved_policy": "count_as_not_confirmed_correct",
  "release_when_not_evaluated": false
}
```

### 7.2 Metric definitions

- `input_items = accepted_weak_binary + verified_binary + unresolved + blocked_input + technical_failure`, xét current disposition, không đếm events/retries làm pairs mới.
- `eligible_items = input_items - blocked_input`; coverage binary tại checkpoint là `(accepted_weak_binary + verified_binary) / eligible_items`. Mẫu số giữ abstain và technical failure; eligible bằng 0 thì metric undefined/not-evaluated, không ghi 100%.
- Labeler-only comparison dùng frozen auto-accepted revisions trước human corrections; corrected export quality báo riêng để không quy công review cho model.
- Trong từng accepted proposed class, reviewer unknown/missing decision chưa xác nhận không tính correct và được báo riêng; không bỏ khỏi denominator để tăng precision.
- Với stratified sample đều trong mỗi stratum, point estimate dùng population weights theo design, không average các strata đơn giản khi kích thước khác nhau. Positive-weight strata không có sample/review đủ -> không có cơ sở pass.
- CI phải theo sampling design đã khóa. Oversampling/cluster/duplicate dependence không được giả như một simple IID sample; audit owner ghi method/assumptions. Không báo bảo đảm thống kê nếu không đáp ứng giả định.
- Accepted-non-match correctness không phải match recall. Candidate omissions cần đánh giá retrieval riêng, không biến missing candidates thành negatives.

## 8. Release contract và artifact layout

`ReleasedLabel`: release ID, item/context/pair IDs, selected revision ID, snapshot/policy version, split, judgment, label, `label_tier=human_verified/silver`, provenance references và integrity hashes. Unknown/fail có disposition report riêng, không nằm binary-label files.

- `human_verified` phải tham chiếu review/adjudication hợp lệ, không bảo đảm con người không bao giờ sai; guideline/reviewer QA vẫn được lưu.
- `silver` phải tham chiếu accepted weak revision và passed quality gate áp dụng đúng population/acceptance policy/class/strata.
- `ReleaseManifest`: status, content hash, schema/config/input hashes, selected revision list hash, class/tier/disposition counts, quality result references và artifact checksums. Không có manifest `complete` thì chưa là release.

```text
data/labeling/<labeling_run_id>/
  input_manifest.json
  run_config.json
  journal.jsonl                     authoritative append-only events
  checkpoints/<sequence>.json      derived state + journal prefix hash
  projections/                     rebuild được; không là nguồn thứ hai
    proposal_events.jsonl
    verification_events.jsonl
    review_events.jsonl
    final_pair_dispositions.jsonl
  restricted/                      raw evidence/model responses/review bundles
  audit/<audit_plan_id>/
    population_manifest.json
    sample.jsonl
    report.json
  staging/<release_attempt_id>/     chưa được consumer coi là release
data/label_releases/<release_id>/
  human_verified.jsonl
  silver.jsonl
  dispositions.jsonl
  quality_report.json
  manifest.json                     complete chỉ sau validation/publish
```

Pilot có thể bắt đầu JSONL; Parquet là optional export sau khi schema/reconciliation pass. Thư mục data ignored khỏi Git không thay ACL/retention. Output root phải được validate không đè raw hoặc published snapshots.

## 9. Journal, idempotency và reason catalog

### Event envelope

Required: `event_id`, `labeling_run_id`, `labeling_item_id` nullable cho run-level event, monotonic `sequence`, `event_type`, `schema_version`, `idempotency_key`, `actor_id`, `occurred_at`, `payload`, `payload_hash`, `previous_event_hash`.

Single writer/lock cho pilot; append một event hoàn chỉnh, flush theo durability policy, rồi cập nhật checkpoint bằng journal prefix hash. Torn-tail/checksum failure phải được phát hiện; recovery giữ artifact lỗi để điều tra, không silently truncate history hoặc tự publish. Replay cùng key/payload là no-op; cùng key khác payload là integrity error. File journal là source of truth; typed projections có thể regenerate. SQL về sau lưu event và typed rows trong cùng transaction.

### Reason codes tối thiểu

| Nhóm | Codes ví dụ | Hành động |
|---|---|---|
| Input | `INVALID_PAIR_SCHEMA`, `ORPHAN_REFERENCE`, `SCOPE_MISMATCH`, `FORBIDDEN_SPLIT`, `POLICY_NOT_APPROVED` | Block pair/run theo severity |
| Evidence | `EVIDENCE_NOT_FOUND`, `SPAN_MISMATCH`, `UNSUPPORTED_DERIVATION`, `AMBIGUOUS_ATTRIBUTE` | Reject/review, không tự đảo label |
| Identity | `INSUFFICIENT_IDENTITY_EVIDENCE`, `DECISIVE_CONFLICT`, `PRODUCER_DISAGREEMENT` | Theo policy: match/non-match có trace hoặc abstain |
| Model | `INVALID_RESPONSE`, `TIMEOUT`, `BUDGET_EXHAUSTED`, `CALL_OUTCOME_UNKNOWN` | Bounded retry/hold/technical failure, không default negative |
| Review | `STALE_REVISION`, `REVIEWER_CONFLICT`, `ADJUDICATION_REQUIRED` | Chặn import hoặc giữ unresolved |
| Quality/release | `AUDIT_INSUFFICIENT`, `QUALITY_TARGET_FAILED`, `UNRESOLVED_AUDIT`, `INCOMPLETE_RELEASE` | HOLD/not-evaluated/fail, không bypass |

Codes/version phải ổn định; messages không echo raw doanh nghiệp vào CLI/log.

## 10. CLI dự kiến — chưa triển khai

| Command group đề xuất | Input | Output/exit behavior |
|---|---|---|
| `emlab labeling validate-input` | manifests, bundles, policy | Validation report; invalid chặn run |
| `emlab labeling run` | frozen input + run config | Journal/projections; partial/error status rõ; không tự release |
| `emlab labeling review-export` / `review-import` | selected items / submitted review files | Blind tasks / versioned decisions + import report |
| `emlab labeling audit-freeze` / `audit-sample` / `audit-report` | accepted revisions, plan, reviewed sample | Frozen population/sample/quality gate |
| `emlab labeling export` | selected revisions + gate + destination | Immutable release hoặc HOLD report |

Đề xuất exit codes: 0 cho command hoàn tất đúng contract (không đồng nghĩa tất cả pairs có nhãn); 1 cho technical/integrity failure; 2 cho blocked/not-evaluated/quality hold. Reports là nguồn xác định run/release status. Không reuse ý nghĩa exit code preflight hiện có mà chưa cập nhật CLI docs/tests.

## 11. Walkthrough giả: input → proposal → verified outcome

Chỉ để test contract: policy giả cho nhóm bút mẫu yêu cầu model + màu + số cây mỗi hộp, với diễn giải đơn vị đã được duyệt. Không áp policy này mặc định cho mọi VTHH.

| Phần | Cặp đủ thông tin | Cặp thiếu thông tin |
|---|---|---|
| Left raw | `Bút mẫu P-01 xanh, hộp 10 cây` | `Bút mẫu P-01 xanh, hộp 10 cây` |
| Right raw | `Hộp 10 bút mẫu P-01 màu xanh` | `Bút mẫu P-01` |
| Evidence profile | Model/color/pack compatible theo approved aliases | Model equal, color/pack missing; không còn sufficient set khác |
| Rule/LLM proposal | `match`, label 1, refs tới các spans hai phía | `unknown`, label null, missing keys rõ |
| Verification | Có thể `accept_weak` nếu mandatory gates/probes pass | `needs_review`; confidence cao cũng không bù evidence thiếu |
| Human review | Có thể xác nhận hoặc sửa theo nguồn/policy | Nếu không lấy được nguồn bổ sung thì `verified + unknown` |
| Export | Human-verified subset hoặc silver nếu V5 đúng scope pass | Disposition unresolved, không có binary training label |

Nếu right thay thành màu khác và policy coi màu là decisive identity key, non-match cần refs về hai giá trị màu, không chỉ lý do "tên khác". Mọi case trên phải được domain owner kiểm tra expected outcomes trước khi dùng làm test oracle.
