# 04 — Sơ đồ luồng, sequence, trạng thái và ERD

Ngày lập: **19/10/2026**. Các sơ đồ mô tả **thiết kế đề xuất**, không phải runtime đã có. Mermaid là source đọc/sửa trong Markdown; SVG là bản tổng quan mở trực tiếp, không cần Mermaid renderer hoặc mạng.

## 1. Bản vẽ SVG

| Bản vẽ | Nội dung |
|---|---|
| [Flow overview](images/flow-overview.svg) | Từ raw/policy đến proposal, verify, review/audit và release/HOLD |
| [ERD — Data](images/erd-data.svg) | Snapshot, record/evidence, policy và candidate context |
| [ERD — Label lifecycle](images/erd-labeling.svg) | Run/item, proposal, verifier, human review và revisions |
| [ERD — Audit/release](images/erd-audit.svg) | Frozen pool, sample, quality gate và released revisions |

![Luồng tạo và verify nhãn](images/flow-overview.svg)

![ERD tổng quan dữ liệu và evidence](images/erd-data.svg)

![ERD tổng quan vòng đời nhãn](images/erd-labeling.svg)

![ERD tổng quan audit và release](images/erd-audit.svg)

SVG ERDs chỉ vẽ các quan hệ chính để dễ xem; các bảng nối/source pointers/cardinalities đầy đủ ở [logical ERD](03-data-model-and-erd.md). Mũi tên ERD đi từ parent sang child, `1:N`; FK nullable/conditional xem constraints, không suy từ một mũi tên tổng quan.

Regenerate bằng Python standard library, không gọi dịch vụ ngoài:

```powershell
python docs/labeling/render_diagrams.py
```

## 2. End-to-end flow và nơi dừng khi lỗi

```mermaid
flowchart TD
    RAW["VTHH + headers + source config"] --> DATA["C1 Data foundation: IDs/scope/evidence/split"]
    POLICY["C0 Approved identity policy"] --> DATA
    DATA --> PAIRS["C2 Frozen candidate pair bundles; label=null"]
    PAIRS --> V0{"V0 Input integrity"}
    V0 -->|"invalid"| BLOCKED["blocked_input + reasons"]
    V0 -->|"valid"| PROFILE["C3 Attribute relations / sufficient / missing / conflicts"]
    PROFILE --> RULES["C4 Rule proposer"]
    RULES --> ROUTE{"Chưa rõ / enabled model?"}
    ROUTE -->|"Có quyền và budget"| LLM["Optional LLM gateway; structured proposal"]
    ROUTE -->|"Rule-only"| VERIFY["C5 V1-V4: evidence / policy / agreement / probes"]
    LLM --> VERIFY
    LLM -->|"Error + exhausted retry"| TECH["technical_failure; không label 0"]
    VERIFY -->|"Binary đủ điều kiện"| WEAK["accepted_weak_binary"]
    VERIFY -->|"Unknown / disagreement"| REVIEW["C7 Blind review / adjudication"]
    VERIFY -->|"Invalid proposal"| REJECT["reject proposal; bounded retry hoặc review"]
    REJECT --> REVIEW
    REVIEW --> HUMAN["verified match/non_match/unknown + new revision"]
    WEAK --> FREEZE["C8 Freeze acceptance pool trước corrections"]
    FREEZE --> AUDIT["Random/stratified sample + independent review"]
    AUDIT --> GATE{"V5 Quality gate"}
    GATE -->|"pass"| SILVER["Silver release eligible"]
    GATE -->|"fail / not_evaluated"| HOLD["HOLD weak batch; report reasons"]
    HUMAN --> EXPORT["C9 Export selected revisions"]
    SILVER --> EXPORT
    EXPORT --> COMPLETE["Immutable release + manifest + provenance"]
```

C6 journal bao quanh toàn bộ transitions, không chỉ cuối job. Unknown verified không vào binary files. Rejected proposal có thể retry với **proposal mới** nếu policy/budget cho phép; không sửa response gốc.

## 3. Sequence xử lý một item

```mermaid
sequenceDiagram
    actor Operator
    participant O as C6 Orchestrator
    participant J as Journal
    participant V as C5 Verifier
    participant E as C3 Evidence profiler
    participant P as C4 Rules/optional LLM
    participant R as C7 Review
    Operator->>O: run(frozen manifest, approved config)
    O->>J: run/item opened + input/config hashes
    O->>V: V0(bundle, references, scope, split)
    alt Invalid input
        V-->>O: blocked + typed reasons
        O->>J: blocked_input revision/disposition
    else Valid input
        O->>E: build profile(raw views, evidence, policy)
        E-->>O: relations + sufficient/missing/conflict keys
        O->>J: producer attempt reserved, budget updated
        O->>P: propose(bundle whitelist, profile, policy)
        alt Timeout/invalid response/budget exhausted
            P-->>O: typed failure, known usage
            O->>J: failure/uncertain outcome + retry decision
            Note over O,J: Retry bounded; crash-unknown call không tự được coi là chưa chạy
        else Proposal received
            P-->>O: proposal + evidence refs
            O->>J: immutable proposal event
            O->>V: V1-V4(proposal, raw evidence, policy)
            V-->>O: accept_weak / needs_review / reject_proposal
            O->>J: verification + new state revision
            opt Need human review
                O->>R: blind context/policy, expected revision
                R-->>O: reviewer judgment / adjudication / unknown
                O->>J: immutable decisions + guarded human revision
            end
        end
    end
    O-->>Operator: counts + artifact refs; chưa tự release
```

## 4. Workflow state machine — không phải binary label

```mermaid
stateDiagram-v2
    [*] --> proposed: valid proposal received
    proposed --> accepted_weak: mandatory gates pass + binary judgment
    proposed --> needs_review: insufficient / disagreement / unknown
    proposed --> rejected: invalid proposal
    rejected --> proposed: new proposal, bounded retry
    rejected --> needs_review: manual route
    accepted_weak --> needs_review: audit flags / evidence issue
    accepted_weak --> verified: human confirmation, new revision
    needs_review --> verified: resolved review / adjudication
    needs_review --> needs_review: disagreement remains
    verified --> verified: authorized correction, new revision
```

- States ở đây là workflow status. `verified` có thể đi kèm judgment unknown và processing disposition unresolved.
- `rejected` là proposal status, không phải pair non-match. Lỗi trước proposal và failures hết retry là processing dispositions riêng, không là states identity.
- Mỗi transition ghi event/revision mới; frozen audit references không đi theo current revision. Đổi policy/snapshot tạo context/run mới, không silently sửa verified result cũ.

## 5. Calibration, final audit và publication

```mermaid
flowchart LR
    DEV["Development: viết rules/prompt/guideline"] --> CAL["Calibration: chọn acceptance policy"]
    CAL --> LOCK["Lock versions/thresholds/sampling protocol"]
    LOCK --> FINAL["Untouched final-audit partition"]
    FINAL --> POOL["Freeze auto-accepted revisions + population hash"]
    POOL --> SAMPLE["Probability sample; giữ strata weights"]
    SAMPLE --> BLIND["Independent blind review / adjudication"]
    BLIND --> REPORT["Correctness / unresolved / CI / coverage / cost"]
    REPORT --> GATE{"Targets + sufficiency pass?"}
    GATE -->|"Yes"| RELEASE["Scoped release; evaluator-only final partition"]
    GATE -->|"No / missing evidence"| HOLD["HOLD + failure report"]
    HOLD -.-> NEW["Nếu tune: version mới và fresh final audit"]
```

Final audit xác nhận trên population/config được định nghĩa, không tự bảo đảm chất lượng trên nguồn hoặc run mới. Release chứa nhãn weak cần gate áp dụng đúng population; human-only subset có provenance riêng. Không dùng final-audit labels để tune/train.

## 6. Sơ đồ truy vết label → nguồn

```mermaid
flowchart TD
    RELEASE["Release member"] --> REV["Exact label revision"]
    REV --> ITEM["Labeling item / run"]
    ITEM --> PAIR["Pair context / candidate run"]
    PAIR --> SNAP["Snapshot + approved policy"]
    PAIR --> VIEW["Left/right record views"]
    VIEW --> EVID["Attributes + source evidence + raw locator"]
    REV --> PROP["Weak: proposal + verification"]
    PROP --> QUALITY["Pool / sample / quality gate"]
    REV --> HUMAN["Human: review round / decisions / adjudication"]
    ITEM --> JOURNAL["Event sequence + config/hash chain"]
```

Tất cả arrows biểu diễn truy vết, không phải inference rằng các records cùng identity. Flow/sequence/ERD phải đọc cùng [contracts](02-components-and-contracts.md), nhất là null semantics và conditional provenance.
