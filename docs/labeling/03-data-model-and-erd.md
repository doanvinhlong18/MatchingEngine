# 03 — Logical data model, ERD và integrity constraints

Ngày lập: **19/10/2026**. Đây là **logical ERD**, không phải migration đã triển khai. Pilot lưu JSONL/journal; cùng quy tắc PK/FK/uniqueness được enforce bằng schema/reference validators. SQL/PostgreSQL chỉ triển khai khi cần concurrency/review service.

Đọc cùng [I/O contracts](02-components-and-contracts.md). Bản SVG mở trực tiếp nằm trong [diagram pack](04-process-diagrams.md); Mermaid dưới đây là ERD chi tiết hơn SVG.

## 1. Ba nhóm dữ liệu

1. Data/evidence: record versions, policy và candidate context. Record ID không phải identity cluster ID.
2. Label lifecycle: run/item, proposals, verifications, human decisions, revisions và journal.
3. Quality/release: frozen populations, samples, audit results và exact released revisions.

`PK` là primary key, `FK` là foreign key. Nullable FKs cho source pointers được kiểm soát bằng conditional constraints. Parent có thể chưa có child; pilot chưa cần tạo các SQL tables này.

## 2. ERD A — Snapshot, evidence và candidates

```mermaid
erDiagram
    SCOPE ||--o{ DATA_SNAPSHOT : contains
    SOURCE ||--o{ RECORD_VIEW : originates
    DATA_SNAPSHOT ||--o{ RECORD_VIEW : freezes
    RECORD_VIEW ||--o{ ATTRIBUTE : has
    RECORD_VIEW ||--o{ SOURCE_EVIDENCE : anchors
    ATTRIBUTE ||--o{ ATTRIBUTE_EVIDENCE : cites
    SOURCE_EVIDENCE ||--o{ ATTRIBUTE_EVIDENCE : supports
    POLICY_VERSION ||--o{ CANDIDATE_RUN : governs
    DATA_SNAPSHOT ||--o{ CANDIDATE_RUN : supplies
    CANDIDATE_RUN ||--o{ PAIR_CONTEXT : selects
    RECORD_VIEW ||--o{ PAIR_CONTEXT : left_view
    RECORD_VIEW ||--o{ PAIR_CONTEXT : right_view

    SCOPE {
        string scope_id PK
        string access_policy_ref
    }
    SOURCE {
        string source_id PK
        string source_config_hash
    }
    DATA_SNAPSHOT {
        string snapshot_id PK
        string scope_id FK
        string content_hash
        string split_manifest_hash
    }
    RECORD_VIEW {
        string record_view_id PK
        string snapshot_id FK
        string source_id FK
        uuid record_id
        string source_row_id
        string group_id
        string split
        string raw_name
        string raw_unit_name
    }
    ATTRIBUTE {
        string attribute_id PK
        string record_view_id FK
        string key
        string status
        string value_json
    }
    SOURCE_EVIDENCE {
        string evidence_id PK
        string record_view_id FK
        string field_path
        int span_start
        int span_end
        string quote
    }
    ATTRIBUTE_EVIDENCE {
        string attribute_id PK, FK
        string evidence_id PK, FK
    }
    POLICY_VERSION {
        string policy_version_id PK
        string config_hash
        string approval_status
    }
    CANDIDATE_RUN {
        string candidate_run_id PK
        string snapshot_id FK
        string policy_version_id FK
        string config_hash
    }
    PAIR_CONTEXT {
        string pair_context_id PK
        string candidate_run_id FK
        string pair_id
        string left_view_id FK
        string right_view_id FK
        string split
        string retrieval_json
    }
```

`record_id` ổn định qua snapshots; `record_view_id` thay khi input/view content thay. Hai left/right edges đều tham chiếu RECORD_VIEW. Một record có thể xuất hiện trong nhiều pairs.

## 3. ERD B — Proposal, verification và review

```mermaid
erDiagram
    CANDIDATE_RUN ||--o{ LABELING_RUN : evaluated_by
    LABELING_RUN ||--o{ LABELING_ITEM : owns
    PAIR_CONTEXT ||--o{ LABELING_ITEM : evaluated_in
    LABELING_ITEM ||--o{ PROPOSAL : receives
    PROPOSAL ||--o{ PROPOSAL_EVIDENCE : cites
    SOURCE_EVIDENCE ||--o{ PROPOSAL_EVIDENCE : supports
    PROPOSAL ||--o{ VERIFICATION : checked_by
    LABELING_ITEM ||--o{ REVIEW_ROUND : reviewed_in
    REVIEW_ROUND ||--o{ REVIEW_DECISION : collects
    ACTOR ||--o{ REVIEW_DECISION : submits
    REVIEW_ROUND ||--o{ ADJUDICATION : resolves
    ACTOR ||--o{ ADJUDICATION : adjudicates
    LABELING_ITEM ||--o{ LABEL_REVISION : versions
    PROPOSAL o|--o{ LABEL_REVISION : weak_source
    VERIFICATION o|--o{ LABEL_REVISION : weak_check
    REVIEW_ROUND o|--o{ LABEL_REVISION : human_source
    ADJUDICATION o|--o{ LABEL_REVISION : resolution
    LABEL_REVISION o|--o{ REVIEW_ROUND : frozen_target
    LABELING_RUN ||--o{ JOURNAL_EVENT : records
    LABELING_ITEM o|--o{ JOURNAL_EVENT : item_events
    ACTOR ||--o{ JOURNAL_EVENT : performs

    LABELING_RUN {
        string labeling_run_id PK
        string candidate_run_id FK
        string config_hash
        string status
    }
    LABELING_ITEM {
        string labeling_item_id PK
        string labeling_run_id FK
        string pair_context_id FK
    }
    PROPOSAL {
        string proposal_id PK
        string labeling_item_id FK
        string producer_kind
        string producer_version
        string judgment
        string input_hash
    }
    PROPOSAL_EVIDENCE {
        string proposal_id PK, FK
        string evidence_id PK, FK
        string purpose PK
    }
    VERIFICATION {
        string verification_id PK
        string proposal_id FK
        string verifier_version
        string outcome
        string gate_results_json
    }
    ACTOR {
        string actor_id PK
        string actor_kind
        string roles_json
    }
    REVIEW_ROUND {
        string review_round_id PK
        string labeling_item_id FK
        string target_label_revision_id FK
        string purpose
        int expected_revision_no
        string blind_view_hash
    }
    REVIEW_DECISION {
        string review_decision_id PK
        string review_round_id FK
        string reviewer_id FK
        string judgment
        string evidence_refs_json
    }
    ADJUDICATION {
        string adjudication_id PK
        string review_round_id FK
        string adjudicator_id FK
        string input_decision_ids_json
        string judgment
    }
    LABEL_REVISION {
        string label_revision_id PK
        string labeling_item_id FK
        int revision_no
        string judgment
        string workflow_status
        string processing_disposition
        string proposal_id FK
        string verification_id FK
        string review_round_id FK
        string adjudication_id FK
    }
    JOURNAL_EVENT {
        string event_id PK
        string labeling_run_id FK
        string labeling_item_id FK
        string actor_id FK
        int sequence
        string idempotency_key
        string payload_hash
    }
```

Review round target FK nullable: case review có thể chưa có accepted label; audit bắt buộc trỏ frozen revision. Nullable revision source FKs không cho phép bỏ provenance: conditional constraints ở mục 5 quy định tổ hợp hợp lệ.

REVIEW_ROUND và LABEL_REVISION không cần tạo circular rows cùng lúc: weak revision tồn tại trước audit round; review xong tạo human revision mới. Case review ban đầu có target null. Current revision pointer là projection từ journal, không phải FK ngược bắt buộc trên item.

## 4. ERD C — Audit population và release

```mermaid
erDiagram
    LABELING_RUN ||--o{ AUDIT_POOL : freezes
    AUDIT_POOL ||--o{ POOL_MEMBER : contains
    LABEL_REVISION ||--o{ POOL_MEMBER : frozen_revision
    AUDIT_POOL ||--o{ AUDIT_PLAN : assessed_by
    AUDIT_PLAN ||--o{ AUDIT_SAMPLE : selects
    POOL_MEMBER ||--o{ AUDIT_SAMPLE : sampled
    REVIEW_ROUND o|--o{ AUDIT_SAMPLE : annotates
    AUDIT_PLAN ||--o{ QUALITY_RESULT : reports
    LABELING_RUN ||--o{ LABEL_RELEASE : publishes
    QUALITY_RESULT o|--o{ LABEL_RELEASE : authorizes_weak
    LABEL_RELEASE ||--o{ RELEASE_MEMBER : contains
    LABEL_REVISION ||--o{ RELEASE_MEMBER : selected

    AUDIT_POOL {
        string pool_id PK
        string labeling_run_id FK
        string purpose
        int freeze_sequence
        string population_hash
    }
    POOL_MEMBER {
        string pool_member_id PK
        string pool_id FK
        string label_revision_id FK
        string stratum_key
    }
    AUDIT_PLAN {
        string audit_plan_id PK
        string pool_id FK
        string config_hash
        string sampling_method
        string interval_method
    }
    AUDIT_SAMPLE {
        string audit_sample_id PK
        string audit_plan_id FK
        string pool_member_id FK
        string review_round_id FK
        decimal selection_probability
    }
    QUALITY_RESULT {
        string quality_result_id PK
        string audit_plan_id FK
        string report_hash
        string gate_status
    }
    LABEL_RELEASE {
        string release_id PK
        string labeling_run_id FK
        string quality_result_id FK
        string content_hash
        string release_kind
        string status
    }
    RELEASE_MEMBER {
        string release_id PK, FK
        string label_revision_id PK, FK
        string label_tier
    }
```

AUDIT_SAMPLE có thể được tạo trước khi cấp review round nên FK nullable; report phải ghi missing/unresolved khi thiếu annotation. Human-only release có thể không có QUALITY_RESULT; silver bắt buộc passed gate đúng population/config. Pilot một release tham chiếu một quality result; nhiều populations/gates thì tách release.

## 5. Keys, constraints và field semantics

| Entity | Unique key / constraints bổ sung |
|---|---|
| SCOPE | Pseudonymous scope key; mapping về company thật trong vùng restricted riêng |
| SOURCE | Source/config hash khóa adapter, không suy source từ basename |
| DATA_SNAPSHOT | Immutable complete manifest; một scope cho pilot; input/split hashes trong manifest |
| RECORD_VIEW | Unique `(snapshot_id,record_id)`; source/scope/row ID theo namespace; raw immutable |
| ATTRIBUTE | Unique `(record_view_id,key,extractor_version)`; missing value null; ambiguous không làm fact |
| SOURCE_EVIDENCE | Exact raw field/quote/span; offsets cùng null hoặc cùng hợp lệ; quote-only phải locate duy nhất |
| ATTRIBUTE_EVIDENCE | Composite PK attribute/evidence; cùng record view; nhiều spans có thể hỗ trợ một derivation |
| POLICY_VERSION | Version/config immutable; domain owner approve; minimal sufficient sets và conflicts trong config |
| CANDIDATE_RUN | Snapshot/policy/strategy hashes immutable; không production index hoặc labels |
| PAIR_CONTEXT | Unique `(candidate_run_id,pair_id)`; non-self; hai views cùng snapshot/scope/split |
| LABELING_RUN | Frozen candidate/producer/verifier/acceptance/budget hashes; baseline methods dùng runs riêng |
| LABELING_ITEM | Unique `(labeling_run_id,pair_context_id)`; context thuộc candidate run đã khóa |
| PROPOSAL | Version/model/prompt/rules và call metadata; judgment/label consistency; không verified |
| PROPOSAL_EVIDENCE | Composite PK proposal/evidence/purpose; evidence đúng view/side; unknown có thể không có links |
| VERIFICATION | Gate checker versions/results; accept weak chỉ khi binary và mandatory gates pass |
| ACTOR | Kind human/service/model; model không có reviewer/adjudicator permission |
| REVIEW_ROUND | Frozen task/policy/blind view; audit target revision thuộc đúng item/pool member |
| REVIEW_DECISION | Một active submission/reviewer/round; corrections append-only; independent review phải khác actor |
| ADJUDICATION | Input decisions thuộc cùng round; unknown được phép; không xóa bất đồng |
| LABEL_REVISION | Unique `(labeling_item_id,revision_no)`; weak cần proposal+passed verification; human cần resolved round/adjudication theo protocol; cross-check label/status/disposition |
| JOURNAL_EVENT | Unique `(labeling_run_id,sequence)` và `(labeling_run_id,idempotency_key)`; hash chain immutable; item nullable chỉ run-level |
| AUDIT_POOL | Freeze trước review/corrections; partition/purpose, acceptance hash và sequence |
| POOL_MEMBER | Unique `(pool_id,labeling_item_id)` qua revision reference; accepted binary revision thuộc run, existed trước freeze; không thay bằng reviewed revision |
| AUDIT_PLAN | Approved targets/method/seed/quotas; đúng frozen pool; calibration và final configs tách biệt |
| AUDIT_SAMPLE | Unique `(audit_plan_id,pool_member_id)`; cùng pool; `0 < probability <= 1`; no replacement |
| QUALITY_RESULT | Pool/sample/review hashes và `pass/fail/not_evaluated`; không reuse khi population/config thay |
| LABEL_RELEASE | New immutable directory; complete sau gates; silver class/strata nằm trong scope passed result |
| RELEASE_MEMBER | Unique item/context trong release qua revision; không gold/silver overlap; unknown không vào binary files |

Item ID trong uniqueness của POOL_MEMBER/RELEASE_MEMBER derive từ label_revision_id, không nhất thiết là cột vật lý thêm. Validator/SQL phải enforce uniqueness theo item, không chỉ revision ID.

## 6. Persistence, concurrency và retention

- **Offline:** journal là source of truth; typed projections/current state rebuild từ committed events. Không append độc lập nhiều files rồi giả atomic.
- **Future SQL:** typed rows, journal và state update trong cùng transaction; unique keys/optimistic revision guards. Chưa triển khai SQL ở pilot.
- **Audit vs case review:** audit annotate frozen target dù current item đã thay; áp dụng correction vào current state phải qua permission/revision check riêng.
- **Final audit isolation:** giữ split/purpose trong release; final-audit labels/pairs ở evaluator-only access, không tự đưa vào development/training hoặc queue tối ưu rules.
- **Retention:** raw evidence/model responses restricted; logs sanitized. Pseudonym scope không đồng nghĩa toàn bộ dữ liệu đã anonymize.
- **Revocation:** data owner quy định retention/revocation. Mark releases bị ảnh hưởng revoked qua event/quy trình, không tạo nhãn giả hoặc xóa lịch sử âm thầm.

## 7. Truy vết một nhãn

```text
Release member → selected LabelRevision → LabelingItem → PairContext
  → CandidateRun → Snapshot / Policy
  → left/right RecordView → Attribute → SourceEvidence → restricted raw locator
  → weak: Proposal → Verification + QualityResult → AuditPlan → frozen PoolMembers
  → human: ReviewRound → ReviewDecisions → Adjudication nếu cần
  → Journal/config/schema hashes
```

Consumer không chỉ nhận `(name_a,name_b,label)` rồi mất policy/evidence/split. Export có thể materialize product fields nhưng references/hashes vẫn phải giữ.
