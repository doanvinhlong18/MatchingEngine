# Tài liệu Material Goods Matching Engine

Xem [README của dự án](../README.md) để hiểu mục đích, luồng đối chiếu hiện tại, API và cách chạy local trên nhánh `do-an`.

## Cấu hình và vận hành

| Nội dung | Tài liệu |
| --- | --- |
| Spring profile `do-an`, policy entropy và phạm vi đánh giá gate | [ConfidenceGate cho đồ án](thesis-confidence-gate.md) |
| Kết nối Engine với dịch vụ Python mmBERT | [Adaptive runbook](adaptive-matching-runbook.md) |
| Thiết lập local, full reindex và chuyển mode | [Local runbook](semantic-search-local-runbook.md) |
| Elasticsearch, Kafka/CDC và TEI | [Elasticsearch](../infra/elasticsearch/README.md) · [Kafka](../infra/kafka/README.md) · [TEI](../infra/tei/README.md) |
| Contract, dữ liệu mẫu và định dạng kết quả | [Đầu vào / đầu ra](du-lieu-input-output-hien-trang.md) |
| Lịch sử lựa chọn và cấu hình habit matching | [Habit matching](habit-matching-rollout.md) |
| Online A/B, feedback và điều kiện đánh giá | [Online evaluation](online-semantic-search-evaluation.md) |

Cấu hình đồ án hiện tại được khai báo trong [application-do-an.yml](../src/main/resources/config/application-do-an.yml), dùng cùng profile hạ tầng, ví dụ `dev,do-an`. Khi tham khảo các runbook ở checkpoint trước, đối chiếu với cấu hình này và tham số khởi động thực tế.

## Kiến trúc và thiết kế

| Nội dung | Tài liệu |
| --- | --- |
| Tổng quan hệ thống và thuật toán | [Tổng quan Matching Engine](tong-quan-material-goods-matching-engine.md) |
| Kiến trúc và định hướng phát triển | [Architecture plan](material-goods-matching-plan.md) |
| Luồng request, CDC, reindex và A/B | [System diagrams](material-goods-matching-system-diagram.md) |
| Báo cáo kỹ thuật | [Technical report](material-goods-semantic-search-technical-report.md) |
| Kế hoạch triển khai | [Implementation plan](material-goods-matching-implementation-plan.md) |
| Thiết kế dữ liệu và quy trình gán nhãn | [Labeling](labeling/README.md) |

## Dữ liệu và đánh giá đồ án

- [Chuẩn bị danh mục synthetic](synthetic-company-seed.md)
- [Chuẩn bị dữ liệu lịch sử hóa đơn](historical-invoice-matching.md)
- [Đánh giá baseline trên dữ liệu history/synthetic](history-synthetic-baseline-evaluation.md)
- [Các checkpoint kiểm chứng hybrid](elasticsearch-hybrid-verification.md)
- [Đánh giá hiệu quả matching trong báo cáo](report/section-5-6-matching-effectiveness.md)
- [Nguồn sơ đồ báo cáo](report/diagram-design/README.md)

Các tài liệu thiết kế và kết quả đánh giá giữ bối cảnh của từng giai đoạn. Đọc kèm cấu hình, bộ dữ liệu và protocol của phép đo; đặc biệt, số đo lịch sử gọi mmBERT cho mọi truy vấn đủ năm ứng viên không phải số đo của luồng định tuyến bằng ConfidenceGate.
