# Tổng quan Material Goods Matching Engine

> Cập nhật theo code ngày 14/10/2026. Xem [mục lục và evidence hiện trạng](README.md) để phân biệt cấu hình source, benchmark và runtime.

## 1. Project làm gì?

Project nhận mô tả hàng hóa từ hóa đơn/chứng từ và tìm vật tư phù hợp nhất trong danh mục của đúng doanh nghiệp.

Ví dụ:

```text
Đầu vào : but bi thien long xanh 0.5mm
Danh mục: Bút bi Thiên Long TL-027, màu xanh, đầu 0.5 mm
```

Hệ thống trả về:

- `matched`: kết quả phù hợp nhất để điền sẵn.
- `candidates`: tối đa 4 kết quả tiếp theo để người dùng chọn lại.
- `confidence`: điểm dùng để xếp hạng, không phải xác suất đúng tuyệt đối.

## 2. Kiến trúc tổng quát

```mermaid
flowchart LR
    BE[BE qua dbtservice] -->|gRPC Match| ME[Matching Engine]
    ME --> SQL[(SQL Server)]
    ME --> ES[(Elasticsearch)]
    ME --> E[TEI embedding 8093]
    ME --> R[TEI reranker 8094]
    SQL --> CDC[CDC / Kafka / normalizer / indexer]
    CDC --> ES
```

Project có hai pipeline tìm kiếm và ba mode phục vụ `LEGACY`, `SHADOW`, `HYBRID`:

- **Legacy**: so sánh chuỗi trực tiếp với catalog trong SQL Server.
- **Hybrid**: kết hợp tìm kiếm từ khóa và tìm kiếm ngữ nghĩa trong Elasticsearch.

Profile `dev` mặc định bật `HYBRID`, TEI embedding, attributes, reranker và indexer. Default của property class vẫn là search tắt/`LEGACY`; profile production chưa bật semantic tường minh. `SHADOW` trả legacy và chạy thêm hybrid để so sánh. A/B evaluation, khi được bật và đủ điều kiện, có thể chọn legacy hoặc hybrid riêng cho request.

Nếu hybrid gặp lỗi hoặc không dùng được, hệ thống quay về legacy cho toàn request; nếu hybrid chỉ trả rỗng ở một mô tả thì chỉ mô tả đó fallback. Embedding lỗi vẫn có thể chạy Elasticsearch lexical-only. Runtime chỉ kiểm tra read alias tồn tại, không tự xác nhận watermark/coverage của catalog.

## 3. Luồng xử lý

```mermaid
flowchart TD
    A[Mô tả đầu vào] --> B[Chuẩn hóa dữ liệu]
    B --> M{Mode / A-B assignment}
    M -->|Legacy| C[Exact / Jaccard / Levenshtein]
    M -->|Hybrid| D[BM25 / Vector Search]
    D --> E[RRF hợp nhất kết quả]
    E --> F[Kiểm tra thuộc tính]
    F --> G[Rerank nếu cần]
    C --> H[Top-5]
    G --> H
```

Các bước chính:

1. Chuyển về chữ thường, bỏ dấu và chuẩn hóa khoảng trắng.
2. Mở rộng alias, ví dụ tên viết tắt thành tên chuẩn.
3. Chuẩn hóa đơn vị, ví dụ `1kg -> 1000g`.
4. Trích xuất model, màu, số lượng, khối lượng và kích thước.
5. Chạy các phương pháp matching và lấy Top-5.

## 4. Các phương pháp so khớp

### Exact Match

So sánh mã hoặc tên sau khi chuẩn hóa. Nếu giống hoàn toàn:

```text
score = 1.0
```

Đây là kết quả chắc chắn nhất và luôn được ưu tiên.

### Token-set Jaccard

So sánh tập từ, không quan tâm thứ tự:

```text
J(A, B) = |A giao B| / |A hợp B|
```

Phù hợp với trường hợp các từ giống nhau nhưng bị đảo vị trí.

### Fuzzy Levenshtein

Đo số ký tự cần thêm, xóa hoặc thay đổi giữa hai chuỗi:

```text
score = 1 - distance(a, b) / max(length(a), length(b))
```

Phù hợp để xử lý lỗi chính tả hoặc thiếu ký tự.

### BM25

Elasticsearch tìm kiếm theo từ khóa và ưu tiên:

- Mã vật tư.
- Tên vật tư.
- Tên và đơn vị tính tổng hợp.

### Vector Search

Model embedding biến query và vật tư thành vector 384 chiều. Các vector gần nhau được xem là gần nhau về ngữ nghĩa.

Phương pháp này giúp tìm được kết quả khi hai mô tả không có nhiều từ giống nhau.

### RRF

RRF hợp nhất thứ hạng của BM25 và Vector Search:

```text
RRF(document) = tong 1 / (60 + rank)
```

Candidate xuất hiện ở cả hai danh sách thường được ưu tiên hơn.

### Attribute Validation

Hệ thống kiểm tra các thuộc tính quan trọng như:

- Model.
- Màu sắc.
- Khối lượng, thể tích và kích thước.
- Nhóm sản phẩm.
- Số lượng và đặc điểm sản phẩm.

Xung đột mạnh sẽ loại candidate non-exact. Xung đột nhẹ bị trừ `0.05` điểm, tối đa `0.15`. Exact được bypass; nếu mọi candidate đều bị loại thì hệ thống dùng lại shortlist trước validation thay vì trả rỗng.

### Reranker

Nếu Top-1 không exact, có ít nhất hai candidate và chênh lệch Top-1/Top-2 không vượt `0,01`, model reranker đọc trực tiếp cặp query-candidate để sắp xếp lại shortlist. Profile `dev` mặc định shortlist `5` (có thể cấu hình); response luôn giới hạn Top-5. Reranker lỗi giữ ranking trước rerank.

## 5. Cách tính điểm

### Legacy

```text
finalScore = max(exactScore, jaccardScore, levenshteinScore)
```

### Hybrid

```text
BM25 + Vector ranking
        ↓
      RRF score
        ↓
Trừ điểm xung đột thuộc tính
        ↓
Reranker nếu kết quả còn mơ hồ
        ↓
      Final score
```

Exact match luôn có điểm `1.0`. Các kết quả non-exact được giới hạn dưới `1.0`.

## 6. Đồng bộ dữ liệu

- **Full reindex** đưa toàn bộ dữ liệu cũ từ SQL Server vào Elasticsearch.
- **CDC + Kafka** đồng bộ các thay đổi mới gần thời gian thực.
- Indexer đọc lại trạng thái mới nhất từ SQL, tạo embedding rồi cập nhật Elasticsearch.
- Dữ liệu luôn được giới hạn theo `sourceId` và `companyId` để không bị lẫn doanh nghiệp.

## 7. Cấu trúc project

```text
src/main/java/.../
|-- grpc/       API Match và SubmitFeedback
|-- query/      Chuẩn hóa query và trích xuất thuộc tính
|-- retrieval/  Exact, Jaccard, Levenshtein
|-- search/     Elasticsearch, vector, RRF và reranker
|-- cdc/        Đồng bộ dữ liệu qua Kafka
|-- repository/ Truy vấn SQL Server
`-- config/     Cấu hình database và routing

infra/          Elasticsearch, Kafka và TEI
benchmark/      Dữ liệu và script đánh giá
docs/           Tài liệu kỹ thuật
```

## 8. Công nghệ chính

### Công nghệ và vai trò

| Công nghệ | Vai trò trong project |
|---|---|
| Java 11 | Ngôn ngữ chính dùng để xây dựng Matching Engine |
| Spring Boot 2.5.5 | Quản lý cấu hình, dependency injection, database, API và vòng đời service |
| gRPC | Giao tiếp tốc độ cao giữa `dbtservice` và Matching Engine |
| Protocol Buffers | Định nghĩa contract cho request, response, candidate và feedback |
| SQL Server | Nguồn dữ liệu gốc của vật tư, đơn vị tính, alias và lịch sử lựa chọn |
| JPA/JDBC + HikariCP | Truy vấn SQL Server và quản lý connection pool |
| Elasticsearch 8.x | Lưu search index, chạy BM25 và vector kNN/HNSW |
| Kafka | Truyền sự kiện thay đổi catalog, hỗ trợ retry, replay và DLQ |
| Debezium CDC | Theo dõi thay đổi trong SQL Server và phát sự kiện sang Kafka |
| TEI | Service chuyên chạy model embedding và reranker |
| ONNX Runtime | Phương án thay thế để chạy embedding trực tiếp trong Java khi chọn provider local |
| Micrometer + Prometheus | Thu thập latency, lỗi, fallback và trạng thái các worker |

### Các model được sử dụng

| Model | Loại model | Vai trò |
|---|---|---|
| `intfloat/multilingual-e5-small` | Bi-encoder embedding đa ngôn ngữ | Biến query và vật tư thành vector 384 chiều để tìm kiếm theo ngữ nghĩa |
| `Alibaba-NLP/gte-multilingual-reranker-base` | Cross-encoder reranker đa ngôn ngữ | Đọc trực tiếp từng cặp query-candidate và sắp xếp lại các kết quả đang có điểm gần nhau |

#### Embedding model

`multilingual-e5-small` được dùng cho hai loại dữ liệu:

```text
query: mô tả người dùng nhập
passage: tên, mã và đơn vị tính của vật tư
```

Model tạo vector 384 chiều. Elasticsearch so sánh các vector bằng cosine similarity để tìm những vật tư gần nghĩa với query.

Embedding phù hợp với trường hợp hai mô tả không giống nhau về mặt chữ nhưng có cùng ý nghĩa. Tuy nhiên, nó chỉ dùng để lấy candidate, không tự quyết định kết quả cuối cùng.

#### Reranker model

`gte-multilingual-reranker-base` nhận trực tiếp:

```text
(mô tả đầu vào, thông tin candidate)
```

Model hiểu mối liên hệ chi tiết giữa hai đoạn văn tốt hơn embedding nhưng xử lý chậm hơn. Vì vậy, nó chỉ chạy trên tối đa 5 candidate khi Top-1 và Top-2 có điểm quá gần nhau.

#### Vai trò của TEI và ONNX

- **TEI Embedding** chạy model E5 như một service riêng tại port `8093`.
- **TEI Reranker** chạy model GTE như một service riêng tại port `8094`.
- **ONNX Runtime** là provider local thay thế cho TEI, chủ yếu phục vụ chạy thử và kiểm tra tính tương đương của model; hệ thống không tự chuyển từ TEI sang ONNX khi đang xử lý request.

Tách model thành TEI service giúp Matching Engine không phải tự quản lý toàn bộ tài nguyên inference và có thể scale model độc lập với service Java.

## 9. Kết quả hiện tại

Trên report held-out local được lưu trong `benchmark/reports/v1/accuracy-elasticsearch-hybrid-tei-phase3-summary.json`, với catalog giả `875` vật tư và `153` query test:

- Accuracy@1: `96,08%`.
- Recall@5: `98,69%`.
- Exact match không bị tụt hạng.
- Thời gian p95 khoảng `71 ms`.

Đây là closed-set synthetic benchmark, không phải độ chính xác/latency production và không phải phép đo lại ngày 14/10/2026.

Artifact local `target/full-reindex-watermark.json` ghi reindex generation `000002` đạt `READY` ngày 05/09/2026, với `54.777` vật tư active trên GR1/GR2. File ngoài Git này không xác nhận runtime hiện tại hay rollout staged/production. Online A/B evaluation đã có code nhưng mặc định tắt; personalization và Learning-to-Rank chưa triển khai.

## 10. Kết luận

> Project kết hợp so sánh chuỗi truyền thống với semantic search. Exact/Jaccard/Levenshtein giúp kết quả ổn định và dễ giải thích; BM25, vector và reranker giúp xử lý các mô tả khó; attribute validation giúp tránh chọn nhầm sản phẩm khác quy cách.

Khi trình bày, có thể nói ngắn gọn:

> “Hệ thống nhận mô tả hàng hóa, chuẩn hóa dữ liệu, tìm candidate bằng cả từ khóa và ngữ nghĩa, kiểm tra lại model/màu/kích thước rồi trả Top-5 vật tư phù hợp nhất. Nếu hệ thống AI gặp lỗi thì vẫn có phương pháp matching truyền thống làm fallback.”
