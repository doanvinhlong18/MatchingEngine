# Tài liệu Material Goods Matching Engine

> Đối chiếu working tree ngày 14/10/2026, trên nền commit `a8870e7`.
> Trạng thái cấu hình, kết quả benchmark và bằng chứng vận hành được ghi riêng; không suy ra production đã rollout từ kết quả local.

## Đọc tài liệu nào?

| Nhu cầu | Tài liệu |
|---|---|
| Chạy Engine ADAPTIVE với Python server độc lập | [Adaptive runbook](adaptive-matching-runbook.md) |
| Hiểu nhanh hệ thống, thuật toán và model | [Tổng quan](tong-quan-material-goods-matching-engine.md) |
| Kiến trúc, nguyên tắc và roadmap | [Architecture plan](material-goods-matching-plan.md) |
| Checklist code và việc rollout còn lại | [Implementation plan](material-goods-matching-implementation-plan.md) |
| Sơ đồ request, CDC, reindex và A/B | [System diagrams](material-goods-matching-system-diagram.md) |
| Báo cáo kỹ thuật đầy đủ | [Technical report](material-goods-semantic-search-technical-report.md) |
| Thiết lập local, full reindex và chuyển mode | [Local runbook](semantic-search-local-runbook.md) |
| Contract, mock data và benchmark schema | [Input/output](du-lieu-input-output-hien-trang.md) |
| Online A/B, feedback, privacy và decision gate | [Online evaluation](online-semantic-search-evaluation.md) |
| Kết quả kiểm chứng theo từng checkpoint | [Hybrid verification](elasticsearch-hybrid-verification.md) |
| Nội dung báo cáo tiến độ | [Slide outline](bao-cao-tien-do-do-an-slide.md) |
| Ưu tiên đồ án 19/10/2026: cơ chế tạo, verify và audit nhãn | [Label generation quality plan](label-generation-quality-plan.md) |
| Kế hoạch triển khai labeling, vai trò, I/O, ERD và sơ đồ SVG | [Labeling implementation pack](labeling/README.md) |

## Cấu hình hiện tại trong source

Environment, command-line và IDE Run Configuration có thể ghi đè các giá trị này. Bảng mô tả default trong source, không phải kết quả gọi health/configprops của process đang chạy.

| Thuộc tính | Profile `dev` | Khi không có override profile |
|---|---|---|
| Search enabled / mode | `true` / `ADAPTIVE` (dev tự nạp adaptive) | `false` / `LEGACY` trong `MaterialSearchProperties` |
| Physical index | `material-goods-v1-000004` | `material-goods-v1-000001` |
| Embedding enabled / provider | `true` / `tei` | `false` / `local-onnx` |
| Attributes / reranker | `true` / `false` | `false` / `false` |
| Indexer | `true` | `false` |
| CDC normalizer | `true` | `false` trong `application.yml` |
| Full reindex enabled / execute | `false` / `false` | `false` / `false` |
| Online evaluation enabled | `false` | `false` |

Cập nhật cấu hình 28/11/2026: profile group `dev` tự nạp `adaptive`, bật Python mmBERT (`8095`), tắt GTE. Mặc định gate là exact-only; entropy chỉ bật khi chỉ rõ policy đã kiểm chứng trên dữ liệu đích. Build/test không đổi mode của process Java cũ, cần restart và xem log `Matching mode=ADAPTIVE`. Tham khảo [Adaptive runbook](adaptive-matching-runbook.md) để cấu hình hoặc rollback.

`application-prod.yml` chưa bật search/indexer/embedding tường minh. Không dùng default `dev` để mô tả production. HTTP là `8084` ở dev, `8086` ở prod; gRPC là `9095`. Elasticsearch `9200`, Kafka `9092`, Kafka Connect `8083`, TEI embedding `8093`, reranker `8094` và mmBERT `8095` là các endpoint local.

Nguồn cấu hình: `src/main/resources/config/application*.yml`, `src/main/java/vn/softdreams/materialmatchingservice/search/MaterialSearchProperties.java`.

## Hành vi request thực tế

- `LEGACY` phục vụ SQL + Exact/Jaccard/Levenshtein; `SHADOW` chạy thêm hybrid để so sánh nhưng vẫn trả legacy; `HYBRID` phục vụ hybrid nếu thành công.
- `ADAPTIVE` dùng E5/BM25/vector retrieval, giữ exact duy nhất hợp lệ và gọi mmBERT cho phần còn lại khi đủ 5 ứng viên. Gate entropy là tùy chọn có policy; NONE/REVIEW trả UNMATCHED. Không dùng GTE trong nhánh này.
- Khi bật A/B và request đủ điều kiện, assignment quyết định phục vụ control legacy hoặc treatment hybrid, độc lập với global mode.
- Hybrid không dùng được hoặc ném lỗi: fallback toàn request về legacy. Hybrid thành công nhưng một mô tả không có candidate: chỉ mô tả đó fallback legacy.
- Query embedding lỗi: thử Elasticsearch lexical-only, không tự chuyển sang ONNX. Reranker lỗi: giữ ranking trước rerank.
- Attribute validation loại hết shortlist: dùng lại danh sách trước validation. Exact bypass validation và không bị reranker đẩy xuống.
- Wire contract là `matched` Top-1 + tối đa bốn `candidates`, mỗi group giữ tất cả unit rows. Có kết quả thì `SUGGESTED`; không có threshold auto-map.
- `isReadAliasReady()` chỉ kiểm tra sự tồn tại read alias. Nó không đọc watermark, xác nhận coverage toàn tenant, freshness hoặc model revision; các điều kiện này phải được kiểm chứng khi rollout.

Nguồn hành vi: `MaterialMatchingGrpcServiceImpl`, `HybridMaterialSearchService`, `ElasticsearchMaterialStore`, `OnlineEvaluationService` và `src/main/proto/material_matching.proto`.

## Bằng chứng hiện có và giới hạn

### Benchmark được commit

`benchmark/datasets/v1/manifest.json`: catalog giả `875` vật tư, split train/dev/test `556/166/153`. Đây là closed-set synthetic benchmark, không phải accuracy production.

`benchmark/reports/v1/accuracy-elasticsearch-hybrid-tei-phase3-summary.json`: Accuracy@1 `96,08%`, Recall@5 `98,69%`, MRR@5 `97,22%`, NDCG@5 `97,60%`, exact regression `0`, warmed p95 `71 ms`, batch `5.186 ms`, `qualityGatePassed=true`. Cấu hình khóa: shortlist `5`, ambiguity margin `0,01`; reranker chạy `3/153` query. Các số này là report có sẵn, không phải benchmark chạy lại ngày 14/10.

### Artifact local ngoài Git

Working tree hiện có `target/full-reindex-watermark.json`, không được Git track:

- Generation `material-goods-v1-000002`, `status=READY`.
- Hoàn tất ngày **05/09/2026 lúc 16:14:12 UTC+7** theo `completedAt`.
- GR1 `21.814`, GR2 `32.963`; snapshot và Elasticsearch active count đều `54.777`.
- Vector `L0` và `L1` bằng nhau trên cả sáu partition trong lần chạy đó; không dùng artifact này để chứng minh case có thay đổi đồng thời trong full scan.

Theo thứ tự thực thi trong `FullReindexCoordinator`, report READY được ghi sau khi chờ L1, kiểm tra count và activate read alias. Đây là evidence cho lần reindex local đó, không chứng minh alias/containers hiện vẫn hoạt động hoặc staged/UAT/production đã đạt gate. Không có kiểm tra live hạ tầng trong lần cập nhật tài liệu này.

Các Surefire XML mang ngày 13/10/2026 hiện có tổng `90` tests, `0` failure, `0` error, `3` skipped. Hai XML khác thuộc tháng 8; cộng mọi XML trong `target` thành `92` sẽ trộn nhiều lần chạy. Đây là artifact lịch sử, không phải test chạy lại trong lần cập nhật này.

## Việc còn lại

- Xác nhận tích hợp BE/dbtservice/FE, migration alias/history và post-commit feedback trên đúng branch/môi trường; code trong Engine không chứng minh deployment của repo khác.
- Kiểm chứng staged full reindex với thay đổi đồng thời, restart/rebalance, coverage/freshness và read alias trên môi trường đích.
- TLS/auth/ACL, secret rotation, dedicated CDC account, dashboard/alert và capacity/HA test.
- A/B mặc định tắt; chưa có kết quả online thực tế để kết luận rollout. Phase 4 personalization và Phase 5 Learning-to-Rank vẫn là roadmap.
