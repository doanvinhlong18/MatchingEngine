# Luồng tạo và kiểm chứng nhãn Entity Matching — Quality First

Ngày chốt phạm vi: **19/10/2026**. Trạng thái: **đặc tả đề xuất, chưa triển khai labeler và chưa có kết quả chất lượng**.

Ưu tiên hiện tại là tạo nhãn có bằng chứng, kiểm chứng từng đề xuất và audit chất lượng của cả luồng. Chưa triển khai training, serving, augmentation, active learning hoặc tối ưu model retrieval.

Tài liệu này cụ thể hóa L3/L4 của [kiến trúc end-to-end](entity-matching-end-to-end-architecture-plan.md), sau contract bàn giao trong [Phase 01](phase-01-data-processing-implementation-plan.md). Implementation dự kiến ở `D:\Work\EntityMatchingLab`; đây chưa phải tính năng có sẵn của repo Python.

Bộ tài liệu triển khai chi tiết: [Labeling implementation pack](labeling/README.md), gồm kế hoạch từng bước/vai trò, input-output contracts, logical ERD và sơ đồ luồng/SVG. Đây là kế hoạch triển khai, không thay đổi trạng thái chưa có labeler ở trên.

## 1. Hiện trạng và mục tiêu

- README EntityMatchingLab hiện ghi nhận scaffold và ingestion preflight chỉ đọc; chưa có canonical publication, candidate exporter, labeler hoặc review engine.
- Khảo sát raw ngày 17/10/2026 trong Phase 01 ghi nhận 5.619 dòng, `materialGoodsID` đều null. Đây không phải nhãn mapping hoặc các thực thể đã được xác minh; không suy số positive từ số tên lặp.
- Policy `sellable_sku` còn provisional. Trước pilot tự nhiên phải chốt task/identity level và ví dụ biên; không mặc định mọi nhóm hàng có cùng identity keys.
- Một bảng đủ để thử single-table matching khi có cặp tự nhiên phù hợp, không đủ để chứng minh mapping hóa đơn sang catalog chưa được cung cấp.

**Mục tiêu kiểm chứng:** cùng một candidate pool và ngân sách, tăng lượng nhãn được chấp nhận tại mức lỗi cho phép; đồng thời giải thích được vì sao mỗi nhãn được chấp nhận, bị bác hoặc phải abstain. Chưa tuyên bố đây là đóng góp mới hoặc đạt độ chính xác cụ thể.

## 2. Ba lớp trách nhiệm độc lập

| Lớp | Trách nhiệm | Không được tự quyết |
|---|---|---|
| Proposer | Rules hoặc LLM đề xuất `match/non_match/unknown`, kèm evidence | Không tự đánh dấu nhãn đã verify hoặc tự cho phép publish |
| Verifier | Kiểm tra contract, evidence, identity policy và consistency; chấp nhận weak proposal hoặc chuyển review | Không suy nhãn đúng chỉ từ similarity/confidence hay evidence quote có tồn tại |
| Human review + audit | Xác minh trường hợp cần thiết và đo chất lượng accepted pool | Không coi review queue khó là mẫu đại diện của toàn bộ nhãn |

Hai prompt hoặc hai model chỉ là hai kênh kiểm tra, không mặc định độc lập thống kê. Human review cũng phải theo policy, cho phép unknown và có adjudication khi bất đồng.

## 3. Contract đầu vào tối thiểu

### 3.1 Identity policy

Policy versioned phải xác định:

- `task_type`: pilot chọn một task, không trộn identity matching với business mapping có hướng.
- `identity_level`, nhóm hàng áp dụng và phạm vi nguồn/scope được phép so sánh.
- Các tổ hợp thuộc tính **đủ để định danh**; không yêu cầu máy móc mọi thuộc tính đều có.
- Thuộc tính nào tạo mâu thuẫn quyết định, cách xử lý alias/đơn vị/quy cách và tình huống còn ambiguous.
- Ví dụ đã review cho match, non-match và không đủ thông tin.

Không tự dùng model/color/pack làm hard constraint khi policy chưa xác nhận. Một mã nội bộ chỉ là identifier có ý nghĩa trong namespace/scope đã được kiểm tra.

### 3.2 Pair bundle

Mỗi cặp có `pair_id`, `left_record_id`, `right_record_id`, `task_type`, `policy_version`, `scope_id`, `snapshot_id`, `split` và `candidate_run_id`.

- Entity references trỏ đến immutable record views: raw name/unit, normalized views nếu có và attributes kèm evidence.
- Evidence có `record_id`, raw field, quote/span với quy ước offset rõ, extraction version và trạng thái observed/derived/missing/ambiguous. Dẫn xuất phải truy ngược được về raw và phép chuyển đổi được phép.
- Giữ retrieval method/rank/score trong metadata để audit; không dùng làm ground truth. Có thể ẩn score khỏi proposer/reviewer trong pilot để tránh phụ thuộc score.
- `ComID/companyID` phục vụ scope/provenance, không đưa làm identity evidence hoặc mặc định đưa vào prompt. Missing scope phải block; cross-scope chỉ được phép khi task policy quy định rõ.
- Không đưa giá, thuế, contact, địa chỉ, full invoice header hoặc XML vào model input mặc định. CLI/log chỉ xuất aggregate counts và reason codes; evidence chi tiết ở vùng restricted.
- Pair ID đối xứng chỉ cho identity task đối xứng. Với mapping có hướng phải giữ thứ tự nguồn/đích. Không gộp các invoice events chỉ vì trùng tên.

Trước labels thật cần adapter tối thiểu tạo bundle hợp lệ. Có thể xây và test labeling engine bằng fabricated bundles trước; không cần dựng toàn bộ hạ tầng training hoặc hệ thống review web.

## 4. Luồng xử lý một cặp

```mermaid
flowchart TD
    PAIR["Pair bundle + policy đã chốt"] --> INPUT["V0: schema / references / scope / split"]
    INPUT -->|"hợp lệ"| EVIDENCE["V1: hồ sơ bằng chứng"]
    INPUT -->|"lỗi"| BLOCK["Blocked / sửa đầu vào"]
    EVIDENCE --> PROPOSE["Rules; LLM tùy chọn cho ca chưa rõ"]
    PROPOSE --> VERIFY["V2-V4: verify đề xuất"]
    VERIFY -->|"đủ điều kiện"| WEAK["Accepted weak proposal"]
    VERIFY -->|"thiếu / bất đồng"| REVIEW["Needs review / abstain"]
    VERIFY -->|"output lỗi"| REJECT["Reject proposal / retry có giới hạn"]
    REVIEW --> HUMAN["Blind review / adjudication"]
    HUMAN --> VERIFIED["Verified judgment hoặc verified unknown"]
    WEAK --> AUDIT["Random / stratified audit độc lập"]
    VERIFIED --> EXPORT["Versioned labels + provenance"]
    AUDIT --> GATE["V5: batch quality gate"]
    GATE -->|"pass"| EXPORT
    GATE -->|"fail / thiếu mẫu"| HOLD["Hold batch hoặc nhóm nhãn liên quan"]
```

### 4.1 Hồ sơ bằng chứng trước khi đề xuất nhãn

Với mỗi thuộc tính, ghi quan hệ `equal/compatible/conflict/missing/ambiguous`. Tách việc đọc được giá trị khỏi việc giá trị đó đủ để quyết định identity.

- `match`: phải chỉ ra tổ hợp bằng chứng đủ theo policy và không còn mâu thuẫn quyết định chưa giải quyết.
- `non_match`: phải chỉ ra khác biệt quyết định có evidence trên hai phía, không chỉ tên khác hoặc score thấp.
- `unknown`: thiếu bằng chứng, có cách hiểu cạnh tranh hoặc chưa giải quyết được mâu thuẫn.

**Không thấy conflict không có nghĩa là match; thiếu thuộc tính không có nghĩa là non-match.** Nếu không còn căn cứ phân biệt thì abstain, không ép label để tăng coverage.

### 4.2 Proposer: rules trước, LLM có kiểm soát

1. Chạy rule families được version hóa; mỗi rule trả judgment hoặc abstain và evidence references.
2. Nếu rules mâu thuẫn hoặc chưa đủ bằng chứng, có thể dùng một LLM adapter để đề xuất bổ sung. Cả rules lẫn LLM đều phải qua verifier.
3. Prompt cung cấp policy và whitelist record fields; nội dung VTHH chỉ là dữ liệu, không phải instruction. Không yêu cầu LLM bổ sung brand/model bằng kiến thức bên ngoài.
4. Yêu cầu structured output gồm judgment, evidence references, decisive/missing keys và reason codes. Confidence tự báo chỉ là metadata tham khảo, không là xác suất đúng đã đo.
5. Evidence thiếu/hallucinated, response sai schema, timeout hoặc hết retry budget không được biến thành negative. Giữ lỗi xử lý riêng với identity unknown.
6. Không gửi raw thật sang provider bên ngoài khi chưa có quyền, cấu hình redaction/retention và budget. Pilot có thể dùng stub/rule-only trước.

## 5. Verify ở đâu và verify điều gì?

| Gate | Kiểm tra | Khi không pass |
|---|---|---|
| V0 — Input integrity | Schema, entity references, snapshot/policy versions, scope và split hợp lệ | Block pair; không gọi model cho bundle sai |
| V1 — Evidence integrity | Quote/span thuộc đúng raw record/field; derivation được phép; extraction chưa chắc chắn không được nâng thành fact | Bác evidence hoặc review extractor; không tự đảo label |
| V2 — Policy sufficiency | Match có đủ identity evidence; non-match có decisive conflict theo policy; missing không bị coi là conflict | Không accept weak proposal; chuyển needs-review/abstain |
| V3 — Proposal agreement | Judgment và evidence không mâu thuẫn; rules/model disagree phải lộ rõ | Review; không đa số phiếu mù quáng giữa nguồn tương quan |
| V4 — Consistency probes | Hành vi của labeler dưới các biến đổi có ngữ nghĩa được kiểm tra | Gắn flag và review; không dùng probe fail làm nhãn đối lập |
| V5 — Batch quality | Accepted pool được audit đúng sampling design, đủ evidence thống kê theo release policy | Hold release hoặc hold strata lỗi; không xuất silver đạt chuẩn bằng confidence tự báo |

V1 chỉ xác nhận nguồn gốc và hợp lệ của diễn giải được kiểm tra; quote có thật chưa chứng minh giá trị trích xuất hoặc kết luận identity đúng. V2 phải giữ evidence-to-policy trace, không chỉ kiểm tra có tên key trong JSON.

V0-V4 pass chỉ cho phép trạng thái `accepted_weak`, chưa là human gold và chưa chứng minh chất lượng cả batch. Verifier tự động không được tự đặt `verified`.

### Consistency probes cho pilot

- Đổi spacing/cách viết đã được xác nhận tương đương: judgment dự kiến không đổi.
- Đổi thứ tự A-B: chỉ yêu cầu đối xứng với identity task đối xứng.
- Che một identity key: chỉ yêu cầu abstain nếu sau khi che **không còn tổ hợp bằng chứng đủ khác**.
- Từ một positive anchor đã được xác minh, thay đúng decisive attribute: kiểm tra labeler có còn accept match sai không. Chỉ dùng anchor development, không sửa test thật để tối ưu pipeline.

Các views dùng để probe có `parent_pair_id` và operator version; không tự đưa vào dataset train hoặc coi đó là nhãn tự nhiên mới. Mọi phép biến đổi cần validator riêng; generator tự khẳng định giữ/đổi identity không đủ.

## 6. Trạng thái nhãn và nguồn tin cậy

Hai trục được lưu riêng:

| Trục | Giá trị |
|---|---|
| Pair judgment | `match`, `non_match`, `unknown` |
| Workflow status | `proposed`, `accepted_weak`, `needs_review`, `verified`, `rejected` |

- `label=1` cho match, `label=0` cho non-match và `label=null` cho unknown; cần đồng thời lưu judgment để không nhầm null với response chưa xử lý.
- `rejected` là bác **proposal**, không biến pair thành non-match. Input/output technical failures có processing disposition riêng.
- `verified + unknown` hợp lệ: reviewer đã xác nhận hiện chưa đủ thông tin; không xuất thành binary training label.
- LLM consensus, repeated names, cùng parent hay transitive closure không tự nâng nhãn lên verified.
- Reviewer correction tạo revision mới; giữ nguyên proposal, verification và review cũ. Gold có thể thay thế silver trong export nhưng không xóa provenance.

Artifacts tối thiểu: `pairs.jsonl`, `proposal_events.jsonl`, `verification_events.jsonl`, `review_events.jsonl`, `final_pair_dispositions.jsonl` và `run_manifest.json`. Pilot dùng local restricted files, chưa bắt buộc FastAPI/PostgreSQL/UI.

Mỗi proposal/event giữ pair reference, producer/model/prompt/rule version, input hash, policy version, evidence, reason codes, parent event và thời điểm. Review bổ sung reviewer/adjudicator IDs và lý do sửa. API keys và hidden model reasoning không lưu vào artifacts.

Manifest khóa hashes/config/versions, budget/retry policy, sampling design và counts. Model version/temperature/seed nếu có giúp truy vết, không bảo đảm provider tái tạo output bit-for-bit; giữ response thực tế theo quyền lưu dữ liệu.

## 7. Human review và audit chất lượng

### 7.1 Hai hàng đợi khác mục đích

- **Review queue:** ưu tiên insufficient evidence, disagreement, suspicious evidence và failed probes để sửa đề xuất cụ thể. Người review có thể yêu cầu bổ sung dữ liệu nguồn thay vì đoán.
- **Audit sample:** lấy random/stratified từ nhãn đã accept, gồm cả ca nhìn dễ; dùng đo chất lượng accepted pool. Giữ sampling probabilities/weights nếu oversample; không dùng accuracy trên review queue thay thế audit.

Reviewer xem raw/attributes/policy, có thể mở thêm dữ liệu được phép khi thiếu context. Review độc lập, ẩn proposal/score ở vòng đầu; một phần mẫu có hai reviewer và adjudicator. Nếu vẫn thiếu thông tin thì unknown, không ép đạt đồng thuận nhị phân.

Audit đo trên accepted pool và proposal revisions đã đóng băng **trước khi thấy nhãn review**. Giữ lỗi/unknown trong báo cáo của phiên bản đó; không xóa cặp sai hoặc lấy nhãn đã sửa để làm đẹp metric của labeler ban đầu. Bản export đã correction là một revision khác, có báo cáo/provenance riêng.

Tách development để chỉnh rules/prompt, calibration để chọn acceptance policy và một final audit/test partition không dùng để tuning. Group/lineage assignment giảm leakage nhưng không chứng minh identity-disjoint; khi review phát hiện leak phải invalidate/rebuild protocol có version.

Nếu final audit fail rồi sửa pipeline, audit cũ thành evidence phát triển; dùng mẫu holdout mới cho lần xác nhận tiếp theo. Ghi số vòng thử và phương pháp đánh giá, không thử nhiều thresholds trên cùng test rồi chọn kết quả đẹp nhất.

### 7.2 Báo cáo tối thiểu

| Metric | Cách hiểu |
|---|---|
| Accepted-match correctness | Tỷ lệ nhãn accepted match được xác minh là match; báo cả unknown khi review |
| Accepted-non-match correctness | Tỷ lệ nhãn accepted non-match được xác minh là non-match; đây không phải match recall |
| Acceptance coverage | Số cặp accepted binary / số cặp eligible trước generation, gồm abstain/error trong mẫu số; báo blocked-input riêng |
| Unknown / technical failure / review rate | Ba nhóm riêng, không giấu lỗi model trong unknown identity |
| Evidence/policy failure rate | Quote sai, extractor sai, insufficient evidence, unsupported conflict theo rule/model family |
| Cost | Calls/tokens nếu có, thời gian review và chi phí cho một nhãn accepted; đơn giá là cấu hình của run |

Định nghĩa correctness bảo thủ: reviewer unknown không tính là confirmed correct; đồng thời báo riêng unresolved fraction. Không loại các ca unknown khỏi mẫu số rồi tuyên bố precision cao hơn.

Tách theo proposed class, rule family, nhóm hàng, missingness, retrieval bucket và natural/probe. Báo counts, sampling weights nếu có và khoảng tin cậy theo sampling design; các event/cặp trùng không được giả làm nhiều quan sát độc lập.

Quality của accepted labels không chứng minh candidate recall. Muốn đánh giá bỏ sót retrieval cần gold/independent retrieval audit có coverage ngoài candidate pool; pair không được retrieve vẫn chưa biết nhãn.

### 7.3 Release gate

Trước pilot phải ghi cấu hình: mức sai số chấp nhận cho từng class, confidence level, audit design/sample sufficiency, unresolved policy, budget và tập áp dụng. Có thể chốt khác nhau cho positive/negative, không chọn sau khi nhìn final audit.

- Thiếu cấu hình hoặc chưa đủ mẫu: `not_evaluated`, không `pass`.
- Chỉ publish silver đạt chuẩn khi class/strata được release có bằng chứng audit đạt policy. Rule/model/policy thay đổi hoặc hold strata phải re-evaluate selection policy, không tái sử dụng kết quả tổng cũ.
- Reviewer-verified labels có thể bàn giao riêng kèm provenance; không gọi cả accepted-weak batch là gold.
- Nếu không có independent review/source evidence để kiểm chứng, chỉ báo consistency/validity; không tuyên bố accuracy hoặc nhãn chất lượng cao.

## 8. Pilot nhỏ trước, chưa sinh nhãn hàng loạt

| Bước | Deliverable | Gate trước khi đi tiếp |
|---|---|---|
| Q0 — Chốt contract | Policy, pair/evidence schemas, state transitions, error/reason catalog | Các ví dụ biên được review; chưa còn default identity ngầm |
| Q1 — Bộ kiểm thử giả | Positive đủ evidence, decisive conflicts, missing/ambiguous fields, IDs/scope lỗi, injected instructions | Expected judgment/disposition ghi trước; không chứa raw doanh nghiệp |
| Q2 — Rule proposer + verifier | Offline pipeline, evidence trace, append-only events, deterministic failure handling | Fake bundles pass/fail đúng test matrix; chưa gọi LLM thật |
| Q3 — LLM adapter tùy chọn | Structured output, stub responses, schema validation, bounded retries/budget | Hallucination/error không qua gate; quyền dùng dữ liệu được xác nhận trước external call |
| Q4 — Natural pilot + review | Một candidate pool đóng băng, development/calibration và independent audit | Review đủ ca missing/conflict/disagreement và random accepted labels, báo sampling design |
| Q5 — Freeze labels/report | Versioned judgments/dispositions, quality/coverage/cost report và manifest | Release gates pass; nếu chưa đủ chứng cứ thì hold, không chuyển sang training |

Natural pilot có thể bắt đầu với budget vài trăm cặp, nhưng con số này là budget proposal, không bảo đảm đủ positive hoặc đủ để xác nhận precision mục tiêu. Candidate mix và cỡ audit được chốt theo dữ liệu/budget; không ép label để làm đẹp tỷ lệ lớp.

Giữ cùng candidate pool/policy/budget khi so rule-only, LLM direct và proposer + verifier để đo incremental value. Rule-only có thể abstain nhiều; report cả quality và coverage, không chọn phương án chỉ vì nó giữ lại ít cặp dễ nhất. Chưa cần train model để kiểm tra chất lượng luồng nhãn.

## 9. Test matrix và điều kiện nghiệm thu thiết kế

| Case giả | Kỳ vọng |
|---|---|
| Đủ tổ hợp identity evidence, không decisive conflict | Match proposal có thể accepted weak sau các gates, chưa verified |
| Cùng tên chung nhưng thiếu identity keys | Unknown/needs-review, không auto-match |
| Decisive conflict theo policy với evidence hai phía | Non-match proposal có thể accepted weak, không dựa score thấp |
| Unit/pack thiếu hoặc extraction ambiguous | Không tự suy quy cách; unknown nếu thiếu evidence đủ |
| Quote bịa hoặc span trỏ sai record | Reject evidence/proposal; không tự đảo nhãn |
| Response có đủ JSON nhưng kết luận không theo evidence/policy | Fail sufficiency/agreement gate hoặc review; schema-valid không đủ |
| Timeout, JSON hỏng, hết retry | Technical failure; không xuất label 0 |
| Scope/reference/split sai | Block trước proposer; không sửa bằng LLM |
| Rules và model mâu thuẫn | Needs-review, không blind majority vote |
| Cùng model trả cùng câu sai qua hai prompt | Consensus không thành verified; vẫn chịu evidence/audit gate |
| Verified unknown hoặc reviewer bất đồng chưa giải quyết | label null, không thành binary gold |
| Duplicate/retry events và reviewer sửa nhãn | Replay idempotent, đúng revision cuối, không double-count pair |
| Reviewer sửa weak match thành non-match | Giữ lịch sử, export revision đã verify, không đồng thời gold/silver |
| Thiếu audit config/mẫu hoặc audit fail | Hold/not-evaluated; không publish silver đạt chuẩn |
| Evidence chứa thông tin restricted | Không xuất raw values vào CLI/log/fixtures công khai |

Mỗi pair đầu vào có đúng một **current final disposition**: accepted-weak binary, verified binary, unresolved (kể cả verified unknown), blocked-input hoặc technical-failure; review/rejected proposals còn mở nằm trong unresolved. Revision/event counts không thay pair counts. Nhãn yếu được accept nhưng batch chưa pass chỉ là nội bộ, chưa phải released silver.

**Kỳ vọng trước triển khai:** không proposal nào tự trở thành gold; mọi binary label có evidence và policy trace; mọi failure/unknown vẫn được đếm; chất lượng batch chỉ được xác nhận sau audit đúng protocol. Kết quả hiện tại mới là đặc tả và kiểm tra tính nhất quán tài liệu, chưa phải các tests runtime đã chạy.

**Bước code đầu tiên đề xuất:** Q0-Q1, sau đó Q2 bằng fabricated pair bundles. Không bắt đầu bằng gọi LLM trên toàn bộ list VTHH; không cần sửa Java matcher hoặc thay TEI.
