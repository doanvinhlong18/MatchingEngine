# 01 — Implementation plan và trách nhiệm

Ngày lập: **19/10/2026**. Mọi bước dưới đây là **kế hoạch**, chưa đánh dấu nghiệm thu. Đọc [contracts](02-components-and-contracts.md) và [ERD](03-data-model-and-erd.md) cùng tài liệu này.

## 1. Vai trò con người

| Vai trò | Trách nhiệm | Quyền/chốt đầu ra | Không được làm |
|---|---|---|---|
| Data owner | Quyền dữ liệu, scope mapping, nguồn và retention | Chấp thuận nguồn, whitelist và external-provider access | Không tự coi ID/tên lặp là nhãn identity |
| Domain owner | Định nghĩa cùng mặt hàng, biến thể, quy cách và alias | Duyệt policy/version, ví dụ biên và thay đổi policy | Không sửa policy theo kết quả final audit để giữ kết quả cũ |
| Pipeline engineer | Schemas, adapters, pairing, proposer/verifier, replay/export | Implement các gate; ghi expected/observed tests | Không tự nâng model output thành verified |
| Reviewer | Đọc pair và policy, xác minh evidence; cho phép unknown | Submit judgment, evidence và lý do | Không đoán khi nguồn không đủ; không xem proposal ở blind round |
| Adjudicator | Giải quyết bất đồng giữa reviews độc lập | Chốt judgment hoặc unknown, giữ lịch sử | Không ghi đè reviews hoặc ép nhị phân |
| Audit owner | Sampling design, calibration/final audit, quality gate | Duyệt quality config và report/release eligibility | Không dùng review queue khó thay accepted-pool sample |
| Operator/release owner | Chạy job theo config đã duyệt, budget, checkpoint và release | Freeze run/pool, publish nếu đủ evidence | Không bypass gate hoặc thay threshold sau khi thấy final audit |

Một người có thể kiêm vai ở pilot nhỏ nhưng phải ghi thực tế. Một người review hai lần không được báo là hai reviewer độc lập. Phân quyền offline dựa trên thư mục/quy trình; chưa có web RBAC được triển khai.

## 2. Mốc và dependency

| Mốc | Steps | Kết quả | Điều kiện chuyển tiếp |
|---|---|---|---|
| L-A — Contract/test harness | S0–S1 | Policy/schema và fabricated cases có expected outcomes | Tách identity judgment khỏi workflow/technical failures |
| L-B — Offline label engine | S2–S4 | Frozen pair inputs, proposer/verifier, journal và stub LLM | Evidence/state/replay tests pass, chưa cần raw external calls |
| L-C — Human verification/QA | S5–S6 | Review/adjudication, frozen pools và audit report | Sampling/revisions đúng; chưa tuyên bố quality nếu thiếu mẫu |
| L-D — Pilot/release | S7–S8 | Immutable release hoặc HOLD report | Human labels và silver được phân biệt, quality gate không bị bypass |

```mermaid
flowchart LR
    S0["S0 Policy"] --> S1["S1 Schemas + journal"]
    S1 --> S2["S2 Data/pair adapter"]
    S1 --> S3["S3 Rules + verifier"]
    S2 --> S4["S4 Gateway + probes"]
    S3 --> S4
    S4 --> S5["S5 Review"]
    S5 --> S6["S6 Audit/calibration"]
    S6 --> S7["S7 Exporter"]
    S7 --> S8["S8 Natural pilot"]
```

S3 có thể bắt đầu với fixtures sau S1, không chờ full natural-data adapter. Đây là dependency kỹ thuật, không phải cho phép gọi model/raw trước gate. Pilot S8 kiểm chứng tích hợp S0–S7, không phải lần đầu chạy unit tests.

## 3. Chi tiết từng bước

### S0 — Chốt policy và quality protocol

- **Owner:** domain owner + audit owner; data owner duyệt quyền dữ liệu.
- **Input:** ví dụ VTHH được phép dùng, task identity, constraints của nguồn và budget dự kiến.
- **Công việc:** xác định minimal sufficient identity sets theo nhóm hàng; decisive conflicts; scope/aliases/units; unknown policy. Định nghĩa precision targets theo class, sampling design, confidence level và budget trước final audit.
- **Output:** policy approved có hash, annotation guideline, reason catalog, quality config hoặc trạng thái `not_evaluated` khi targets chưa chốt.
- **Verify:** policy provisional bị chặn ở natural run; missing != conflict; cùng tên nhưng thiếu identity keys không mặc định match; không policy nào mặc nhiên dùng ComID làm feature.
- **Gate:** domain owner ký version. Nếu chưa đủ dữ liệu xác định identity, thu hẹp nhóm hàng/task hoặc giữ unknown, không tự thêm giả định.

### S1 — Schemas, fabricated fixtures và journal

- **Owner:** pipeline engineer; domain owner duyệt expected judgments.
- **Input:** S0 contracts; các case giả trong [test matrix](../label-generation-quality-plan.md).
- **Công việc:** strict schemas, deterministic IDs/content hashes, enums, reference validation, append-only event envelope và single-writer replay. Tạo fixtures cho sufficient/conflict/missing/ambiguous/invalid inputs và adversarial model responses.
- **Output:** Python schemas, fixtures, expected-results manifest, journal reader/writer và reducers; chưa có provider client thật.
- **Verify:** không coercion ID/label; fabricated data only; replay duplicate event không double-count; conflicting duplicate idempotency key bị từ chối; corrupt/truncated journal tail không bị hiểu là valid release.
- **Gate:** tests phân biệt judgment, proposal rejection, blocked input và technical failure; state transition trái quyền bị chặn.

### S2 — Minimal data adapter và pair handoff

- **Owner:** pipeline engineer + data owner.
- **Input:** canonical snapshot/Phase 01 D7 artifacts; hoặc fabricated records để phát triển. Raw list chưa có snapshot phải đi qua data-foundation gate trước.
- **Công việc:** bổ sung record-version/evidence references; validate scope; freeze lineage/split assignments; import candidates hoặc chạy lexical baseline trên research inputs riêng; bỏ self/duplicate/forbidden cross-scope/cross-split pairs.
- **Output:** snapshot manifest, record views, evidence và frozen pair bundles; invalid references vào input-error report. Pair labels vẫn null.
- **Verify:** cùng ID khác source/scope không collision; snapshot có raw change phải có view ID mới; quote/span truy đúng raw; candidates có retrieval provenance nhưng không có inferred labels.
- **Gate:** không orphan references, không sửa raw hoặc ghi production index. Nếu không có candidates tự nhiên đủ dùng, report coverage limitation, không bịa positive.

### S3 — Rule proposer và evidence/policy verifier

- **Owner:** pipeline engineer; domain owner duyệt rule families.
- **Input:** policy approved và pair bundles hợp lệ/fixtures.
- **Công việc:** attribute relation profile; label functions trả judgment + evidence; V0–V3 validate schema/references/evidence/sufficiency/conflict. Unknown/disagreement tạo review task, không blind majority vote.
- **Output:** proposal/verification journal events, current item dispositions, evidence failure report và reason counts.
- **Verify:** same-name-only không match; unsupported conflict không non-match; quote tồn tại nhưng suy luận sai vẫn fail; verifier không được gán verified. Rules cũng phải qua gate như LLM.
- **Gate:** golden fabricated cases đúng expected outcomes, deterministic replay có cùng logical revisions, bounded processing khi input lỗi.

### S4 — LLM gateway tùy chọn và consistency probes

- **Owner:** pipeline engineer; data owner/operator duyệt enable thực tế.
- **Input:** S3 pairs/profiles; provider-neutral prompt schema, whitelist, budget và stub responses.
- **Công việc:** structured response parser, prompt/model versions, retry/timeouts, call-attempt journal; V4 probes trên development inputs. Chỉ external call sau permission gate; rule-only run không phụ thuộc gateway.
- **Output:** model proposals/call events, usage/errors, probe observations và verifier decisions. Raw responses restricted, secrets không lưu.
- **Verify:** malformed JSON, fabricated evidence, prompt injection trong tên hàng, contradiction, timeout/rate limit và budget exhaustion không tạo label 0. Retry ghi cost/call riêng; resumed run không lặp accepted decisions.
- **Gate:** stub tests pass; một model/two prompts không được tính là independent verification. External dry run chỉ có budget nhỏ đã duyệt, không tự gọi trên toàn list.

### S5 — Review và adjudication offline

- **Owner:** reviewers/adjudicator; engineer làm export/import tooling.
- **Input:** needs-review items hoặc frozen audit sample, raw/policy allowlist và blind task package.
- **Công việc:** reviewer-independent round, strict response import, scope/role/revision checks, evidence validation; adjudication khi bất đồng. CLI/file workflow trước, chưa làm web UI.
- **Output:** immutable review decisions, adjudication và label revisions có provenance; unresolved vẫn label null.
- **Verify:** blind package không lộ proposed judgment/score; stale revision không silently overwrite; model không submit human review; unknown verified vẫn không thành binary gold.
- **Gate:** mỗi reviewed label chỉ có một authoritative current revision; giữ source proposal và review lịch sử; thiếu adjudication không tự chốt majority.

### S6 — Freeze population, calibration và final audit

- **Owner:** audit owner; operator thực hiện selection; reviewers blind.
- **Input:** accepted-weak revisions, eligible pair manifest, split/group hashes và audit config.
- **Công việc:** freeze acceptance pool trước review; lấy mẫu không hoàn lại theo strata/class với selection probabilities. Calibration chọn acceptance policy, sau đó lock config trước final audit chưa dùng để tuning.
- **Output:** pool manifest, sample/tasks, weighted quality report, intervals theo sampling design, unresolved fraction, per-stratum failures và `pass/fail/not_evaluated` gate.
- **Verify:** sample thành viên đúng frozen revision; n/N hoặc probability truy được; missing labels/reviewer unknown không bị loại để tăng correctness; class/stratum chưa đủ mẫu không pass. Review corrections không sửa metric của pool cũ.
- **Gate:** report không đồng nhất accepted-non-match correctness với match recall; quality targets chưa chốt hoặc thiếu audit evidence -> HOLD. Final audit fail mà tune tiếp phải dùng holdout mới và version mới.

### S7 — Release exporter, lineage và rollback

- **Owner:** pipeline engineer + release owner; audit owner duyệt weak release.
- **Input:** selected label revisions, quality result/config, snapshot/policy/journal hashes và quyền output root.
- **Công việc:** validate referential integrity/reconciliation; tách human-verified binary, released silver và unknown/fail reports. Build staging; publish thư mục mới bằng completion manifest sau mọi gate; không overwrite release cũ.
- **Output:** release manifest, label files, revision/evidence references và quality report; hoặc HOLD manifest không có nhãn weak được release.
- **Verify:** một item không đồng thời gold/silver; label 1/0/null đúng judgment; no incomplete release; output không nằm đè raw; rerun cùng content không nhân labels; rollback bằng chọn lại release version cũ, không sửa lịch sử.
- **Gate:** chưa audit không phát hành silver đạt chuẩn. Có thể export human-verified subset riêng kèm guideline/provenance mà không gọi cả batch là gold.

### S8 — Natural pilot và báo cáo nghiệm thu

- **Owner:** toàn bộ vai trò theo trách nhiệm trên.
- **Input:** S0–S7 pass trên fixtures; một natural snapshot/pair pool đủ quyền; budget và held-out protocol đã khóa.
- **Công việc:** chạy rule-only trước; LLM direct và proposer+verifier là comparator khi được enable, cùng pair pool/budget definition. Chỉ chạy vài trăm cặp nếu phù hợp budget, không coi cỡ này tự đủ chứng minh precision.
- **Comparator safety:** baseline/ablation bỏ một cơ chế kiểm chứng chỉ tạo experimental proposals/report; không được bypass privacy, held-out isolation hoặc production release gate để xuất nhãn đạt chuẩn.
- **Output:** run manifests, review/audit labels, quality–coverage–cost comparison, failures/limitations và release/HOLD decision.
- **Verify:** có đủ trace từ label về raw/policy; không báo synthetic/probe là natural; không sửa test để đẹp kết quả; mọi pair có current disposition.
- **Gate:** báo cáo đúng observed results, kể cả abstain nhiều/không đủ positives/không đủ mẫu. Chưa chuyển training để bù việc chất lượng nhãn chưa được kiểm chứng.

## 4. Deliverables theo implementation package

Các paths sau là **đề xuất**, chưa được tạo trong repo Python:

```text
configs/labeling/              policy, rules, prompt, quality và run configs
src/entity_matching/labeling/
  contracts.py                schemas/enums và references
  policy.py                   load/validate approved identity policy
  input_adapter.py            Phase 01 -> record views/pair bundles
  evidence.py                 source spans, derivation và attribute relations
  pairing.py                  IDs, scope/split guards; import retrieval output
  proposers/rules.py           versioned labeling functions
  proposers/llm.py             provider-neutral gateway + stub
  verification.py             V0–V4 và reason traces
  probes.py                   development-only consistency observations
  journal.py                  append/replay/idempotency/checkpoints
  review.py                   blind tasks/import/adjudication
  audit.py                    population freeze/sample/report/gate
  export.py                   revisions/reconciliation/staging/release
tests/labeling/                fabricated fixtures + unit/integration cases
```

Không scaffold các lớp không cần cho logical step đang làm. Nếu S1 chỉ cần contracts/journal, chưa tạo sẵn UI/service/database modules rỗng.

## 5. Bộ kiểm chứng trước nghiệm thu

| Nhóm | Expected behavior | Evidence phải lưu |
|---|---|---|
| Identity/evidence | Không tự suy đủ identity khi missing; conflict cần policy/evidence | Case ID, expected/observed judgment và reason |
| State/replay | Exactly one current revision/item; duplicate event idempotent | Replay hash, counts và event sequence |
| Failures | Timeout/budget/schema failures không trở thành negative | Attempt journal và technical-failure disposition |
| Human review | Blind round, provenance, stale import guard, unknown allowed | Task hash, reviewer decision và adjudication |
| Audit | Frozen pool, sampling probabilities, giữ unresolved | Population/sample/report hashes và audit method |
| Release | Quality gate đúng, no overwrite/raw leakage, no gold/silver overlap | Export manifest, integrity report, completion marker |

Khi triển khai trong EntityMatchingLab dùng test/lint commands của repo (`uv run --locked pytest`, `uv run --locked ruff check .`, `uv run --locked ruff format --check .`). Lượt lập tài liệu này không chạy labeling runtime tests vì runtime chưa tồn tại.
