# Kế hoạch triển khai hệ thống tạo và kiểm chứng nhãn VTHH

Ngày lập: **19/10/2026**. Trạng thái: **thiết kế để triển khai**, không phải tính năng đã có hoặc kết quả thực nghiệm.

## 1. Mục tiêu và ranh giới

Xây một luồng offline có thể giải thích, replay và audit: **dữ liệu VTHH → candidate pairs → đề xuất nhãn → verify → human review/audit → bộ nhãn có version**. Ưu tiên chất lượng nhãn trước số lượng; không biến unknown hoặc lỗi kỹ thuật thành negative.

- Pilot chỉ làm **identity matching đối xứng**, theo identity policy được chuyên gia duyệt. `sellable_sku` hiện còn provisional, chưa được coi là policy đã chốt.
- Input nghiệp vụ là list VTHH kèm IDs, units và scope/provenance; input trực tiếp của labeler là **pair bundles**, không phải một mảng tên đưa thẳng vào LLM.
- Một list chưa có catalog đích không chứng minh được mapping hóa đơn → catalog. Business mapping có hướng là scope khác.
- Chưa làm training, serving, augmentation, active learning, review web UI hoặc database service. PostgreSQL là lựa chọn persistence về sau, không là dependency để chạy pilot.
- Không tự gửi raw doanh nghiệp sang LLM bên ngoài, không copy raw vào tài liệu/fixtures và không ghi vào index production.

## 2. Bộ tài liệu

| Tài liệu | Nội dung | Người đọc chính |
|---|---|---|
| [01 — Implementation plan](01-implementation-plan.md) | Bước thực hiện, dependencies, vai trò, deliverables, test/acceptance gates | Người triển khai, domain owner, người nghiệm thu |
| [02 — Components và I/O contracts](02-components-and-contracts.md) | Chức năng từng phần; schemas, input/output, ví dụ giả, lỗi và artifact layout | Developer, reviewer, người tích hợp dữ liệu |
| [03 — Data model và ERD](03-data-model-and-erd.md) | Entities, PK/FK, cardinalities, constraints, event sourcing và publication | Developer, người thiết kế dữ liệu |
| [04 — Process diagrams](04-process-diagrams.md) | Flow tổng thể, sequence, state machine, audit/release và bản SVG mở trực tiếp | Tất cả vai trò |
| [Nguyên tắc quality-first](../label-generation-quality-plan.md) | Ranh giới proposer/verifier/audit; gates V0–V5 và pilot Q0–Q5 | Người chốt phương pháp |
| [Data foundation Phase 01](../phase-01-data-processing-implementation-plan.md) | D0–D7: ingest, evidence, split và unlabeled handoff | Người chuẩn bị dữ liệu |

## 3. Hiện trạng đã đối chiếu

Theo source/README của `D:\Work\EntityMatchingLab` khi lập tài liệu:

- Có Python package, strict schemas, configs và CLI preflight read-only. Không mặc định đã có canonical snapshot/candidate publication hoặc labeler.
- `CanonicalEntity` hiện có `entity_id` là record ID, `identity_id=null`, raw fields và optional normalized/attribute views. Adapter của kế hoạch này phải giữ nghĩa đó; không đổi entity ID thành identity cluster ID.
- `Evidence` hiện mới có field/text. Contract labeling cần bổ sung evidence IDs, record-version references và offsets/derivation validation; không coi schema hiện tại đã đáp ứng contract mới.
- Tài liệu raw khảo sát ngày 17/10/2026 ghi nhận 5.619 dòng, không có `materialGoodsID` được gán. Counts này là evidence lịch sử, không phải xác nhận một ingest hoặc audit mới.

Source implementation dự kiến ở repo Python. Bộ tài liệu này được lưu trong repo Engine hiện tại để tiếp nối thiết kế; **chưa copy hoặc triển khai nó sang EntityMatchingLab trong lượt lập kế hoạch**.

## 4. Luồng và nguyên tắc tin cậy

```text
Nguồn + headers + source config                 Domain expert duyệt policy
                ↓                                         ↓
Canonical records + source evidence → Pair bundles + policy version
                                              ↓
                                  Rules / optional LLM proposer
                                              ↓
                                  V0–V4 verifier + event journal
                                      ↙                  ↘
                              Accepted weak           Needs review
                                      ↓                  ↓
                            Frozen pool + audit    Independent review
                                      ↓                  ↓
                               V5 quality gate     Verified judgment
                                      ↘                  ↙
                              Versioned release hoặc HOLD
```

`accepted_weak` không phải gold. Quote có thật không chứng minh kết luận đúng. LLM consensus không phải independent human verification. Test/audit đã dùng để sửa pipeline không còn là untouched final evaluation.

## 5. Điểm bắt đầu triển khai

1. Duyệt task policy và output contracts; chọn các ví dụ biên cùng domain owner.
2. Xây schemas, fabricated pair fixtures và journal trước, chưa gọi LLM thật.
3. Làm rule proposer + deterministic verifier; bổ sung model gateway qua stub.
4. Chỉ chạy natural pilot khi data handoff và quyền dùng dữ liệu đạt gate.
5. Freeze acceptance policy trước final audit; chỉ release nhãn theo đúng loại và gate đã pass.

Tiêu chí hoàn tất không phải số calls thành công: phải chứng minh state transitions đúng, evidence truy được về raw, unknown/failure được giữ, audit đúng population và export không nâng nhãn yếu thành gold.
