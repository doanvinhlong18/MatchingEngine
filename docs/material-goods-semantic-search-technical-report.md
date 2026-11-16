# Báo cáo kỹ thuật hệ thống Material Goods Semantic Search

> Ngày cập nhật theo code: 14/10/2026
> Phạm vi: Material Goods Matching Engine, pipeline đồng bộ catalog, semantic search và toàn bộ roadmap Phase 0-5  
> Trạng thái: dev mặc định HYBRID/TEI; Phase 3 pass local gate, có watermark reindex local READY ngày 05/09/2026; staged/production chưa xác nhận. Xem [hiện trạng và nguồn evidence](README.md).

## 1. Tóm tắt điều hành

Hệ thống giải quyết bài toán ánh xạ mô tả hàng hóa, vật tư trên chứng từ vào danh mục vật tư hàng hóa (VTHH) của đúng doanh nghiệp. Dữ liệu đầu vào thường không đồng nhất: thiếu dấu, viết tắt, sai chính tả, đảo thứ tự từ, dùng tên gọi tương đương hoặc chứa quy cách như màu sắc, khối lượng, kích thước và mã model.

Giải pháp hiện tại kết hợp hai lớp tìm kiếm:

- **Legacy lexical**: đọc catalog của doanh nghiệp từ SQL Server và chấm điểm bằng exact match, Jaccard token-set và Levenshtein.
- **Hybrid semantic**: Elasticsearch BM25 kết hợp vector kNN, hợp nhất bằng Reciprocal Rank Fusion (RRF), kiểm tra thuộc tính và rerank bằng cross-encoder TEI.

Hệ thống luôn trả danh sách kết quả liên quan nhất để người dùng kiểm tra:

- Top-1 được đặt vào trường `matched` và được pre-fill trên luồng nghiệp vụ.
- Tối đa bốn kết quả tiếp theo nằm trong `candidates`.
- Khi có candidate, trạng thái luôn là `SUGGESTED`; hệ thống không dùng confidence để tự động xác nhận mapping.
- Chỉ trả `UNMATCHED` khi mô tả rỗng hoặc không có catalog/candidate phù hợp để xử lý.

Dữ liệu catalog được đưa vào Elasticsearch bằng hai cơ chế bổ sung cho nhau:

- Dữ liệu đã tồn tại trong DB được nạp bằng **full reindex đọc trực tiếp trạng thái hiện tại**.
- Thay đổi mới được đồng bộ gần thời gian thực bằng **SQL Server CDC → Debezium → Kafka → normalizer → indexer**.

Phase 3 đã đạt quality gate local với Accuracy@1 `96,08%`, Recall@5 `98,69%`, MRR@5 `97,22%`, NDCG@5 `97,60%`, exact regression bằng `0`, warmed p95 `71 ms` và batch 153 query `5.186 ms`.

Các số liệu này thuộc report closed-set synthetic đã lưu, với catalog giả `875` vật tư, không phải accuracy/latency production hoặc phép đo lại ngày 14/10. Code cũng đã có online A/B evaluation legacy vs full Phase 3: assignment theo invoice/draft, exposure, post-commit feedback telemetry, privacy-safe JSONL và script decision gate; experiment mặc định tắt, chưa có kết quả online thực tế.

Roadmap đầy đủ còn hai lớp xếp hạng phía sau semantic MVP: Phase 4 dùng lịch sử lựa chọn để ưu tiên theo thói quen company/user/partner, Phase 5 dùng Learning-to-Rank khi đã có đủ feedback thật. Cả hai phase chỉ thay đổi thứ tự danh sách gợi ý; không tự động xác nhận mapping và không được vượt qua exact evidence hoặc hard business constraints.

## 2. Mô tả bài toán

### 2.1. Bối cảnh nghiệp vụ

Khi tạo chứng từ, hệ thống nhận một hoặc nhiều mô tả hàng hóa từ dữ liệu ngoài, hóa đơn hoặc nội dung người dùng nhập. Mỗi mô tả cần được đối chiếu với danh mục `MaterialGoods` của đúng `CompanyID` để:

- Gợi ý vật tư hàng hóa phù hợp nhất.
- Điền sẵn mã, tên, đơn vị tính và các tài khoản liên quan.
- Cho phép người dùng xem và chọn lại từ danh sách Top-5.
- Giảm thao tác thủ công nhưng không tự xác nhận một kết quả chưa được người dùng kiểm tra.

### 2.2. Khó khăn của dữ liệu đầu vào

Một mặt hàng có thể được viết theo nhiều cách:

- Khác dấu hoặc khác kiểu chữ: `but bi`, `Bút bi`, `BÚT BI`.
- Khác thứ tự token: `bút bi Thiên Long xanh` và `xanh bút bi Thiên Long`.
- Có lỗi gõ hoặc thiếu ký tự.
- Dùng alias, tên thương mại hoặc tên viết tắt.
- Cùng ngữ nghĩa nhưng ít từ trùng nhau.
- Có thuộc tính phân biệt mạnh: model, màu, số lượng, khối lượng, thể tích, chiều dài, đường kính hoặc cỡ đầu bút.
- Catalog nằm trên nhiều source DB và nhiều tenant; cùng UUID hoặc cùng tên không được phép làm lẫn dữ liệu giữa các nguồn/doanh nghiệp.

### 2.3. Yêu cầu chính

Hệ thống phải đáp ứng đồng thời các yêu cầu sau:

1. Luôn giới hạn tìm kiếm theo đúng source và `CompanyID`.
2. Bảo vệ exact code/name, không để mô hình neural làm tụt kết quả chắc chắn.
3. Tìm được các trường hợp ít trùng chữ nhưng gần nghĩa.
4. Không chọn nhầm sản phẩm chỉ vì tên gần giống nhưng quy cách xung đột.
5. Trả tối đa năm vật tư: Top-1 trong `matched` và tối đa bốn candidate thay thế, giữ tất cả đơn vị tính của từng vật tư.
6. Có fallback khi Elasticsearch hoặc TEI không khả dụng.
7. Đồng bộ được cả dữ liệu lịch sử và thay đổi phát sinh mới mà không khóa DB nghiệp vụ.
8. Hỗ trợ retry, replay, DLQ, quan sát tiến độ và rollout an toàn.

## 3. Phạm vi và nguyên tắc thiết kế

### 3.1. Trong phạm vi

- Tìm kiếm lexical và semantic cho danh mục VTHH.
- Đồng bộ bốn bảng nguồn: `MaterialGoods`, `MaterialGoodsConvertUnit`, `Unit`, `MaterialAlias`.
- Full reindex dữ liệu đang tồn tại.
- Incremental synchronization bằng CDC/Kafka.
- Elasticsearch BM25, vector kNN và RRF.
- Attribute validation và TEI reranking.
- Feature flag cho `legacy`, `shadow`, `hybrid`, embedding, attributes, reranker và indexer.
- Benchmark Accuracy@1, Recall@5, MRR@5, NDCG@5 và latency.

### 3.2. Ngoài phạm vi hiện tại

- Không tự động trả `AUTO_MATCHED` dựa trên confidence.
- Không xây một Python ML service riêng; inference dùng TEI đóng gói sẵn.
- Không dùng Redis làm transaction coordinator hoặc nơi lưu indexing watermark.
- Không dùng distributed transaction giữa Kafka, TEI và Elasticsearch.
- Chưa triển khai Learning-to-Rank; đây là hướng phát triển sau MVP.
- Chưa đưa mapping memory/personalization vào request path chính.

## 4. Kiến trúc tổng thể

```mermaid
flowchart LR
    FE[FE Angular] --> BE[BE nghiệp vụ :9000]
    BE --> DBT[dbtservice]
    DBT -->|gRPC| ME[Matching Engine :9095]

    ME --> LEGACY[Legacy lexical trên SQL Server]
    ME --> ES[Elasticsearch :9200]
    ME --> TEIE[TEI Embedding :8093]
    ME --> TEIR[TEI Reranker :8094]

    DB1[(SQL Server GR1)] --> CDC1[Debezium CDC]
    DB2[(SQL Server GR2)] --> CDC2[Debezium CDC]
    CDC1 --> KAFKA[Kafka]
    CDC2 --> KAFKA
    KAFKA --> NORMALIZER[Change Normalizer]
    NORMALIZER --> INDEXER[Search Indexer]
    INDEXER --> DB1
    INDEXER --> DB2
    INDEXER --> TEIE
    INDEXER --> ES
```

Các lớp chính:

| Lớp | Trách nhiệm |
|---|---|
| FE/BE/dbtservice | Nhận yêu cầu nghiệp vụ, truyền context tenant/routing và hiển thị Top-1 + candidates |
| Matching Engine | Normalize query, chạy legacy hoặc hybrid search, bảo vệ contract và fallback |
| SQL Server | Source of truth của catalog theo từng source DB/tenant |
| Debezium/Kafka | Capture, lưu giữ, phân vùng và replay thay đổi catalog |
| Normalizer | Chuyển raw Debezium envelope thành dirty event canonical theo aggregate |
| Indexer | Reload trạng thái mới nhất từ DB, tạo embedding, upsert active document hoặc tombstone |
| Elasticsearch | Lưu document lexical/vector và thực hiện BM25 + kNN |
| TEI Embedding | Sinh vector 384 chiều cho query và document |
| TEI Reranker | Cross-encoder chấm lại shortlist còn mơ hồ |

Matching Engine dùng HTTP `8084` cho application/management endpoint và gRPC `9095` cho request matching. Hai TEI service chạy độc lập tại `8093` và `8094`, do đó có thể scale, restart hoặc rollback riêng.

## 5. Flow xử lý query end-to-end

```mermaid
flowchart TD
    A[BE gửi danh sách mô tả] --> B[dbtservice truyền gRPC + routing-key]
    B --> C[Query normalization]
    C --> D{Search mode}
    D -->|LEGACY| E[SQL candidate pool theo CompanyID]
    E --> F[Exact + Token Set + Fuzzy]
    D -->|SHADOW/HYBRID| G[Kiểm tra read alias READY]
    G --> H[TEI query embedding]
    H --> I[BM25 Top-50 + kNN Top-50]
    I --> J[RRF union/dedupe]
    J --> K[Exact protection]
    K --> L[Attribute validation]
    L --> M{Shortlist mơ hồ?}
    M -->|Có| N[TEI reranker]
    M -->|Không| O[Giữ ranking hiện tại]
    N --> P[Top-1 + tối đa 4 candidates]
    O --> P
    F --> P
    P --> Q[Status SUGGESTED]
```

### 5.1. Chuẩn hóa query

`QueryProcessor` thực hiện pipeline:

1. Giữ một bản semantic text gần với mô tả gốc để embedding không mất ngữ nghĩa.
2. Chuyển bản lexical sang lowercase, không dấu và chuẩn hóa khoảng trắng/ký tự.
3. Mở rộng alias theo company nếu có dữ liệu `MaterialAlias`.
4. Chuẩn hóa đơn vị về dạng canonical phục vụ so sánh.
5. Tokenize cho lexical retrieval.
6. Trích xuất attribute có kiểu dữ liệu rõ ràng.

Hệ thống tách semantic text và lexical text vì hai mục tiêu khác nhau: embedding cần câu tự nhiên, trong khi exact/token/fuzzy cần biểu diễn ổn định để so sánh.

### 5.2. Legacy lexical retrieval

Ở mode `LEGACY`, service đọc một lần toàn bộ VTHH active của đúng `CompanyID`, sau đó chấm tất cả mô tả trong request bằng ba retriever Java:

- **Exact normalized match**: code hoặc name khớp hoàn toàn, score `1.0`.
- **Token-set Jaccard**:

  ```text
  J(A, B) = |A ∩ B| / |A ∪ B|
  ```

- **Normalized Levenshtein similarity**:

  ```text
  score = 1 - distance(a, b) / max(length(a), length(b))
  ```

Candidate được dedupe theo `MaterialGoodsID`; nếu nhiều retriever tìm thấy cùng candidate thì giữ score lớn nhất. Tie-break lần lượt theo score giảm dần, code tăng dần không phân biệt hoa thường và UUID tăng dần.

Legacy là fallback cuối cùng vì không phụ thuộc Elasticsearch/TEI. Nhược điểm là phải chấm toàn bộ catalog của tenant và không xử lý tốt các mô tả gần nghĩa nhưng ít trùng chữ.

### 5.3. Hybrid retrieval

Ở mode `SHADOW` hoặc `HYBRID`, hệ thống chỉ chạy hybrid khi read alias đã `READY` và có source tương ứng với `routing-key`.

Elasticsearch chạy hai nhánh candidate song song về mặt logic:

- **Lexical/BM25**: ưu tiên exact term trên `normalizedCode` và `normalizedName`, sau đó tìm trên `materialGoodsCode`, `materialGoodsName` và `searchText`.
- **Semantic/kNN**: tạo query embedding rồi tìm nearest neighbors trên vector `embedding` theo cosine similarity.

Cấu hình hiện tại lấy tối đa 50 lexical candidates, 50 vector candidates và dùng `num_candidates=200` cho kNN.

### 5.4. Hợp nhất bằng RRF

Hai danh sách được union và dedupe theo `MaterialGoodsID`. RRF không cộng trực tiếp BM25 score với cosine score vì hai thang điểm không đồng nhất:

```text
RRF(document) = Σ 1 / (k + rank_i)
```

Trong đó `k=60`; `rank_i` là thứ hạng document ở từng nhánh lexical hoặc semantic. Score RRF được chuẩn hóa về khoảng dùng nội bộ. Exact code/name được gán ưu tiên cao nhất và luôn đứng trước non-exact candidate.

Lexical Java score vẫn được tính trên candidate union để làm tie-break ổn định, không thay thế RRF.

### 5.5. Attribute validation

Attribute validation chạy sau RRF và trước reranker. Schema v1 hiện trích xuất:

- Model/SKU code.
- Màu cụ thể và wildcard màu (`nhiều màu`, `đa màu`, `màu lẫn`).
- Số lượng chiếc và số màu.
- Khối lượng canonical theo gram.
- Thể tích canonical theo milliliter.
- Chiều dài canonical theo millimeter.
- Đường kính và cỡ đầu bút.
- Nhóm sản phẩm, ưu tiên các nhóm regression trong benchmark như bút bi, bút gel, bút chì, bút máy, bút dạ, giấy, vở, keo, ghim, thước.
- Một số feature phân biệt như bấm, xóa được, acrylic, dạ quang, lục giác, trong suốt.

Số thập phân được lưu/so sánh bằng `BigDecimal` để tránh sai số nhị phân khi đổi đơn vị. Quy tắc validation mang tính bảo thủ:

- **HARD reject** chỉ xảy ra khi cả query và candidate đều có bằng chứng chắc chắn nhưng giá trị xung đột.
- **SOFT penalty** áp dụng cho khác biệt quy cách/feature ít chắc chắn hơn; penalty mặc định `0.05`, tổng tối đa `0.15`.
- Thuộc tính thiếu hoặc không nhận diện được không được coi là conflict.
- Wildcard màu không xung đột với một màu cụ thể.
- Exact code/name bypass validation.
- Nếu tất cả candidate bị HARD reject, hệ thống trả lại ranking trước validation để không biến một request có dữ liệu thành rỗng.

### 5.6. TEI reranking

Reranker là cross-encoder `Alibaba-NLP/gte-multilingual-reranker-base`. Khác embedding bi-encoder, reranker nhận trực tiếp cặp query-candidate nên đánh giá tương quan chi tiết hơn nhưng chi phí cao hơn.

Để kiểm soát latency, reranker chỉ chạy khi:

- Có ít nhất hai candidate.
- Top-1 không phải exact match.
- Chênh lệch Top-1/Top-2 nhỏ hơn hoặc bằng ambiguity margin `0.01`.
- Chỉ rerank shortlist tối đa `5` candidate.

Candidate text đưa vào reranker gồm tên, mã và các đơn vị tính. Attribute penalty vẫn được trừ sau neural score. Exact candidate tiếp tục được bảo vệ.

Reranker fail-open: timeout, network error, HTTP `408/429/5xx`, response sai số lượng, score `NaN/Infinity` hoặc circuit breaker mở đều giữ nguyên thứ tự RRF/attribute thay vì làm hỏng request.

Circuit breaker hiện dùng:

- Cửa sổ 20 request.
- Tối thiểu 10 request trước khi đánh giá.
- Mở khi tỷ lệ lỗi từ 50%.
- Giữ trạng thái open 30 giây.
- Thử 3 request ở half-open.

### 5.7. Kết quả và contract

Contract protobuf hiện có trường status, score/confidence, `matched` và `candidates`. Quy ước runtime:

- `matched`: Top-1.
- `candidates`: vị trí 2 đến 5.
- `SUGGESTED`: có ít nhất một candidate.
- `UNMATCHED`: query rỗng hoặc không có candidate.

Tên trường `confidence` trong protobuf được giữ để tương thích contract cũ, nhưng giá trị hiện tại là ranking score nội bộ, không phải xác suất đã calibration và không được dùng để auto-map.

## 6. Flow dữ liệu đã tồn tại: full reindex

CDC cấu hình `snapshot.mode=no_data`, vì vậy chỉ capture thay đổi sau khi connector bắt đầu. Dữ liệu đã tồn tại trong SQL Server được xử lý bằng full reindex:

```text
SQL Server current state
  → keyset pagination theo MaterialGoods.ID, page 500
  → reload MaterialGoods + Unit + MaterialGoodsConvertUnit
  → build normalized/search/semantic fields
  → TEI passage embedding theo batch tối đa 32
  → Elasticsearch bulk upsert với external version
```

### 6.1. Vì sao không dùng transaction log để migrate dữ liệu cũ

Transaction log/CDC không đảm bảo còn giữ toàn bộ lịch sử trước thời điểm connector hoạt động. Full scan đọc trực tiếp trạng thái hiện tại của DB nên không phụ thuộc log cũ và không bỏ sót record active đã tồn tại lâu.

### 6.2. Keyset pagination

Mỗi source được quét theo `ID > lastId ORDER BY ID`, page size 500. Cách này ổn định hơn offset pagination trên catalog lớn và tránh chi phí tăng dần khi page number cao.

### 6.3. L0/L1 barrier và alias switch

Để DB vẫn có thể phát sinh ghi trong lúc snapshot:

1. Capture end-offset vector `L0` trước khi scan.
2. Full scan và index trạng thái hiện tại.
3. CDC tiếp tục ghi các thay đổi phát sinh vào Kafka.
4. Capture vector `L1` sau khi scan xong.
5. Chờ consumer group `material-search-indexer-v1` commit tới `L1` trên mọi partition.
6. Kiểm tra số document active theo toàn index và từng source.
7. Atomic switch `material-goods-read-v1` sang physical generation mới.
8. Ghi `target/full-reindex-watermark.json` với status `READY`.

Chỉ sau bước 7-8 mới được chuyển request mode sang `HYBRID`.

## 7. Flow dữ liệu mới: CDC và incremental indexing

```mermaid
flowchart LR
    T[4 bảng SQL Server] --> D[Debezium SQL Server CDC]
    D --> R[8 raw topics theo 2 source]
    R --> N[material-change-normalizer-v1]
    N --> MG[material-goods-dirty-v1]
    N --> AL[material-alias-dirty-v1]
    MG --> I[material-search-indexer-v1]
    I --> DB[(Reload aggregate hiện tại từ DB)]
    DB --> E[TEI passage embedding]
    E --> ES[(Elasticsearch active/tombstone upsert)]
```

### 7.1. Raw CDC topics

Mỗi source có topic riêng cho từng bảng:

```text
cdc.<sourceId>.<database>.dbo.MaterialGoods
cdc.<sourceId>.<database>.dbo.MaterialGoodsConvertUnit
cdc.<sourceId>.<database>.dbo.Unit
cdc.<sourceId>.<database>.dbo.MaterialAlias
```

Với hai source GR1/GR2, hệ thống có tám raw catalog topics. Raw payload giữ Debezium envelope và source position/LSN để phục vụ trace và replay.

### 7.2. Change normalizer

Consumer group `material-change-normalizer-v1` chuyển raw event về dirty event canonical:

- `MaterialGoods` thay đổi → dirty chính `MaterialGoodsID` đó.
- `MaterialGoodsConvertUnit` thay đổi → dirty `MaterialGoodsID` cha.
- `Unit` thay đổi → tra các MaterialGoods đang dùng unit và fan-out dirty event theo batch.
- `MaterialAlias` thay đổi → dirty alias theo scope global/company, không reindex toàn catalog.

Dirty key catalog có dạng:

```text
sourceId | companyId | materialGoodsId
```

Hai topic `material-goods-dirty-v1` và `material-alias-dirty-v1` dùng log compaction. Việc phát dirty key thay vì ghép toàn bộ row payload giúp downstream luôn reload trạng thái hiện tại, tránh một retry cũ ghi đè snapshot mới.

### 7.3. Search indexer

Consumer group `material-search-indexer-v1`:

1. Đọc dirty events và coalesce các event trùng aggregate trong micro-batch.
2. Chọn đúng datasource bằng `sourceId`/routing registry.
3. Reload aggregate từ `MaterialGoods`, main unit và convert units.
4. Nếu record active: build document, tạo embedding và bulk upsert.
5. Nếu record bị xóa/inactive hoặc không còn thuộc company dự kiến: upsert tombstone với `isActive=false`.
6. Chỉ commit Kafka offset sau khi Elasticsearch ACK hoặc event đã được publish thành công sang retry/DLQ.

Indexer có 6 raw workers, 3 retry workers và mặc định poll tối đa 100 records. Coalesce diễn ra trong poll batch, nhưng `MaterialSearchIndexerService.index()` hiện reload/embed/upsert từng aggregate; batch embedding tối đa 32 chủ yếu được tận dụng ở query batch và full scan. Khả năng scale ngang bị giới hạn bởi số Kafka partitions.

## 8. Mô hình dữ liệu Elasticsearch

### 8.1. Document identity và tenant isolation

Document ID:

```text
sourceId | companyId | materialGoodsId
```

Elasticsearch routing:

```text
sourceId | companyId
```

Thiết kế này tránh collision giữa nhiều source DB và đảm bảo query chỉ tìm trong shard/routing của đúng tenant.

### 8.2. Các nhóm field chính

| Nhóm | Field tiêu biểu | Mục đích |
|---|---|---|
| Identity | `documentId`, `sourceId`, `database`, `companyId`, `materialGoodsId` | Phân biệt source/tenant/aggregate |
| Trạng thái | `isActive`, `tombstone` | Upsert hoặc loại record không còn hiệu lực |
| Nghiệp vụ | code, name, type, repository/account fields, units | Trả dữ liệu cho Top-1/Top-5 |
| Lexical | `normalizedCode`, `normalizedName`, `searchText` | Exact term và BM25 |
| Semantic | `semanticText`, `embeddingModelId`, `embedding` | Sinh/kiểm soát vector model |
| Trace | `sourcePosition`, `indexTopic`, `indexPartition`, `indexOffset`, `indexedAt` | Audit và chẩn đoán freshness |

Mapping dùng `dynamic: strict` để lỗi schema không âm thầm tạo field ngoài dự kiến. Text analyzer dùng lowercase + ASCII folding. Vector có 384 chiều, cosine similarity và HNSW (`m=16`, `ef_construction=100`).

### 8.3. Idempotency và versioning

Bulk upsert dùng Elasticsearch external version với `external_gte`. Document key ổn định và version theo source/index position giúp xử lý at-least-once: event có thể được chạy lại nhưng version cũ không được phép ghi đè trạng thái mới hơn. HTTP `409 version conflict` được phân loại là stale event thay vì lỗi toàn batch.

Đổi embedding model hoặc revision bắt buộc tạo physical index generation mới và full reindex; đổi riêng reranker không cần reindex vì reranker chỉ chạy request time.

## 9. Các cách xử lý dữ liệu

### 9.1. Chuẩn hóa chuỗi

- Unicode/không dấu cho lexical key.
- Lowercase/uppercase canonical tùy mục đích.
- Loại dấu câu không cần thiết và gộp khoảng trắng.
- Giữ semantic text riêng để không làm mất ngữ cảnh tự nhiên.
- Alias expansion theo tenant.
- Tokenization dùng chung giữa query và candidate.

### 9.2. Chuẩn hóa đơn vị và số

- `kg → g`, `l → ml`, `m/cm → mm`.
- Decimal dấu phẩy hoặc dấu chấm được đưa về `BigDecimal` canonical.
- Phân biệt mass, volume, length, tip và diameter thay vì so sánh số trần.
- Không suy diễn conflict nếu một phía thiếu giá trị.

### 9.3. Xử lý dữ liệu nhiều bảng

Elasticsearch lưu một document theo aggregate MaterialGoods. Thay vì index từng row của bảng convert unit, indexer reload và gộp:

- Thông tin chính từ `MaterialGoods`.
- Đơn vị chính từ `UnitID`.
- Danh sách đơn vị quy đổi từ `MaterialGoodsConvertUnit + Unit`.
- Alias được quản lý theo cache/query expansion riêng.

### 9.4. Xử lý dữ liệu xóa/inactive

Nếu aggregate không còn tồn tại, sai company hoặc `IsActive != 1`, repository tạo tombstone metadata và upsert bằng cùng document identity. Query luôn filter `isActive=true`, vì vậy trạng thái cũ bị loại khỏi kết quả một cách idempotent mà vẫn giữ được trace phục vụ chẩn đoán.

### 9.5. Batch và concurrency

- Full reindex page: 500 records.
- TEI embedding batch: tối đa 32 texts.
- Indexer raw concurrency: 6.
- Indexer retry concurrency: 3.
- Reranker concurrency: 4.
- Reranker chỉ chạy shortlist 5 khi query mơ hồ.

Các giới hạn này cân bằng throughput, memory và latency trên môi trường CPU local.

## 10. Retry, lỗi và tính nhất quán

### 10.1. Delivery model

Pipeline dùng at-least-once delivery, không cố tạo distributed transaction. Tính đúng đắn dựa trên:

- Kafka offset chỉ commit sau ACK downstream.
- Dirty event chỉ mang identity; downstream reload trạng thái hiện tại.
- Document key ổn định.
- External version chống stale write.
- Retry/replay có thể chạy lặp an toàn.

### 10.2. Retry tiers

Sau các lần retry nhanh `1s → 5s → 15s`, lỗi transient được chuyển qua:

```text
1 phút → 10 phút → 1 giờ
```

Tier một giờ có thể tiếp tục quay vòng cho lỗi hạ tầng kéo dài. Normalizer và indexer có retry topic/DLQ riêng để không trộn hai loại lỗi.

### 10.3. Phân loại lỗi

- **Transient**: timeout, network, TEI `408/429/5xx`, Elasticsearch/Kafka tạm thời lỗi → retry.
- **Poison event**: schema/payload không hợp lệ có thể xác định → DLQ và commit sau khi DLQ ACK.
- **Unknown/programming error**: ghi diagnostic, pause đúng partition và không commit qua offset lỗi.
- **Query-time TEI lỗi**: fail-open về lexical-only hoặc giữ ranking trước rerank.
- **Hybrid không dùng được hoặc search lỗi**: fallback toàn request về legacy. Nếu hybrid chạy thành công nhưng không có candidate ở riêng một query, chỉ query đó fallback legacy. Runtime chỉ kiểm tra read alias tồn tại, không tự xác nhận coverage toàn tenant, freshness, watermark hay model revision.

### 10.4. Watermark

Không có một global watermark cho nhiều DB độc lập. Hệ thống theo dõi vector theo source/topic-partition:

- Source capture position/LSN của Debezium.
- Kafka committed offset của normalizer/indexer.
- L0/L1 snapshot barrier của full reindex.

## 11. Technology stack

| Thành phần | Công nghệ/phiên bản | Vai trò |
|---|---|---|
| Ngôn ngữ | Java 11 | Matching Engine, normalizer, indexer, query pipeline |
| Framework | Spring Boot 2.5.5 | Application runtime/configuration |
| Platform dependencies | JHipster 7.3.1 | Dependency/platform conventions |
| ORM/JDBC | Hibernate 5.4.32.Final, Spring JDBC | Legacy queries và aggregate reload |
| API nội bộ | gRPC 1.50.2 | dbtservice gọi Matching Engine |
| Serialization contract | Protobuf 3.21.7 | Match/feedback contract |
| Message broker | Apache Kafka 4.0.2, KRaft | Raw CDC, dirty, retry, DLQ, replay |
| CDC connector | Debezium SQL Server 3.2.6.Final | Đọc SQL Server CDC/LSN |
| Search engine | Elasticsearch 8.19.20 | BM25, kNN, HNSW, index aliases |
| Search UI | Kibana 8.19.20 | Query, kiểm tra index và vận hành local |
| Inference runtime | Hugging Face TEI CPU 1.9.3 | Embedding và cross-encoder reranking |
| Embedding model | `intfloat/multilingual-e5-small` | Vector đa ngôn ngữ 384 chiều |
| Reranker model | `Alibaba-NLP/gte-multilingual-reranker-base` | Rerank cặp query-candidate |
| Database | Microsoft SQL Server | Catalog/source of truth |
| Metrics | Micrometer/Prometheus endpoints | Counter, timer, gauge cho CDC/search/TEI |
| Build/test | Maven/JUnit | Build, unit/integration/benchmark tests |
| Local infrastructure | Docker Compose | Kafka, Connect, Elasticsearch, Kibana, TEI |

Model và container image đều được pin revision/digest. Điều này giúp benchmark, full reindex và runtime dùng đúng cùng artifact, tránh drift do tag `latest`.

## 12. Chế độ chạy và feature flags

### 12.1. Search mode

| Mode | Hành vi |
|---|---|
| `LEGACY` | Chỉ trả kết quả lexical từ SQL Server; dùng trong bootstrap hoặc khi hybrid chưa READY |
| `SHADOW` | Vẫn trả legacy nhưng chạy hybrid để log/so sánh, không tác động người dùng |
| `HYBRID` | Trả kết quả BM25 + kNN + RRF + attributes + optional reranker |

Quy trình rollout đúng:

```text
LEGACY → full reindex + L1 barrier + read alias READY → SHADOW → HYBRID
```

### 12.2. Feature flags độc lập

- `MATERIAL_SEARCH_ENABLED`
- `MATERIAL_SEARCH_MODE`
- `MATERIAL_SEARCH_EMBEDDING_ENABLED`
- `MATERIAL_SEARCH_EMBEDDING_PROVIDER`
- `MATERIAL_SEARCH_ATTRIBUTES_ENABLED`
- `MATERIAL_SEARCH_RERANKER_ENABLED`
- `MATERIAL_SEARCH_INDEXER_ENABLED`
- `MATERIAL_CDC_NORMALIZER_ENABLED`

Trong `application-dev.yml` hiện tại, search mặc định bật với mode `HYBRID`, physical index `material-goods-v1-000002`, provider `tei`; embedding/attributes/reranker/indexer/normalizer đều mặc định bật. Property class vẫn mặc định search tắt/`LEGACY`, provider `local-onnx`; `application-prod.yml` chưa bật semantic tường minh. Environment/command-line/IDE có thể override các giá trị này; cấu hình source không chứng minh process đang chạy dùng đúng mode.

Bootstrap lần đầu phải chủ động đặt `MATERIAL_SEARCH_MODE=LEGACY`, `MATERIAL_SEARCH_INDEXER_ENABLED=false`, normalizer bật và online evaluation tắt. Không chỉ xóa biến indexer cũ vì default dev hiện là `true`. Khi rollout môi trường mới, vẫn phải xác nhận watermark/read alias/coverage và shadow trước khi phục vụ hybrid; request path không đọc watermark để tự enforce toàn bộ gate.

### 12.3. Online A/B evaluation

Đây là experiment tạm thời, không phải phase mới và không tự đổi global mode hoặc đóng Phase 2.

1. Caller gửi `MatchRequest.experiment_key` ổn định theo invoice/draft, cùng routing/source/company hợp lệ.
2. Nếu flag bật, kill switch tắt và company nằm trong allowlist, SHA-256 của `hashSalt|experimentId|sourceId|companyId|experimentKey` quyết định control/treatment, mặc định 50/50.
3. Trước exposure, service kiểm tra read alias. Check fail thì hủy assignment và phục vụ theo global mode, không trả evaluation fields. Treatment lỗi hybrid sau check hoặc query hybrid rỗng thì fallback legacy và log `TREATMENT_FALLBACK` cho intent-to-treat.
4. Mỗi unique raw description trong một call có exposure; duplicate dùng chung result/exposure. Response thêm `evaluation_exposure_id` và `evaluation_required` cho non-exact có candidate; không trả variant.
5. Caller thu rating `CORRECT/INCORRECT`, selected ID và presented IDs, gửi `SubmitFeedback` với `feedback_event_id` ổn định sau khi chứng từ commit. UI bắt rating và post-commit delivery là tích hợp ngoài repo Engine, không được suy ra đã chạy từ code tại đây.
6. Evaluation event đi stdout/rolling JSONL, dữ liệu định danh được HMAC-SHA256. SQL `MaterialGoodsMappingHistory` vẫn lưu raw input/ID nghiệp vụ. Logging evaluation thành công nhưng SQL history lỗi vẫn ACK `success=true`; ACK không chứng minh cả hai nơi đã ghi.

Startup validation của active experiment yêu cầu search/embedding/attributes/reranker bật, allowlist và experiment ID/salt/HMAC key không rỗng, treatment percent `0..100`. Exposure context và dedup là cache memory có size/TTL, không dùng chung giữa instance; restart có thể làm feedback thành variant `UNKNOWN`, report cần exposure log để join lại.

Report mặc định cần 14 ngày, 1.000 confirmed non-exact lines và 100 invoice mỗi variant; Top-1 acceptance uplift ít nhất 3 điểm phần trăm, cận dưới clustered-bootstrap 95% trên 0, Top-5 delta không thấp hơn -1 điểm, exact regression 0, fallback không quá 2%, treatment Matching Engine p95 không quá 500 ms. Top-1 acceptance dựa trên selected rank, explicit correctness là metric riêng. Xem [online evaluation](online-semantic-search-evaluation.md) để biết kill switch, retention, contract và lệnh phân tích.

## 13. Observability

### 13.1. Metrics đã có

Các nhóm metric chính:

- CDC normalizer: worker count, paused partitions, last-success timestamp, input/mapped/noop/tombstone, retry tier, DLQ, publish latency, DB lookup và unit fan-out.
- Indexer: input success, coalesced events, upsert/tombstone, retry tier, publish channel, stale version và paused partitions.
- Elasticsearch: operation success/failure và operation latency.
- Embedding: inference latency theo provider/kind.
- Attributes: hard/soft conflict theo loại, exact bypass, accepted/rejected và all-rejected fallback.
- Reranker: request outcome, fallback reason, latency, shortlist size, skipped reason, circuit state/rejection/transition.
- Reindex: outcome `ready` và watermark report.
- Online evaluation: exposure/feedback/logging counters và search latency theo experiment/variant; không dùng ID nghiệp vụ làm metric label.

### 13.2. Log cần theo dõi

- Matching Engine log khi chạy IDE/service: gRPC request, fallback, normalizer/indexer, reindex progress.
- Kafka Connect container: connector/task status, SQL Server CDC lỗi và source offset.
- Kafka broker: topic/consumer-group hạ tầng.
- TEI embedding/reranker containers: model load, health và inference error.
- Elasticsearch container/Kibana: index, alias, count và query error.

### 13.3. Alert cần hoàn thiện cho staged/production

- Connector hoặc task không `RUNNING`.
- CDC source/transaction log sắp vượt retention.
- Consumer lag vượt safety window của Kafka retention.
- Retry/DLQ tăng liên tục.
- Partition bị pause.
- Index freshness vượt SLA.
- TEI/Elasticsearch error rate hoặc p95 latency vượt ngưỡng.
- Reranker circuit breaker mở thường xuyên.

## 14. Benchmark và quality gate

### 14.1. Quy trình đánh giá

- Train/dev dùng để bổ sung rule và tune shortlist/margin.
- Held-out `queries-test.json` chỉ chạy sau khi khóa cấu hình.
- So sánh riêng bốn mode: TEI baseline, attributes-only, reranker-only và full Phase 3.
- Không chọn cấu hình trên held-out test để tránh data leakage.

### 14.2. Gate bắt buộc

| Chỉ số | Gate |
|---|---:|
| Accuracy@1 | ≥ 94,77% |
| Recall@5 | ≥ 98,69% |
| Exact regression | 0 |
| Warmed single-query p95 | ≤ 500 ms |
| Batch 153 queries | ≤ 10.000 ms |
| MRR@5, NDCG@5 | Không thấp hơn TEI baseline |

### 14.3. Kết quả Phase 3

| Chỉ số | Kết quả |
|---|---:|
| Accuracy@1 | 96,08% |
| Recall@5 | 98,69% |
| MRR@5 | 97,22% |
| NDCG@5 | 97,60% |
| Exact regression | 0 |
| Warmed p95 | 71 ms |
| Batch 153 queries | 5.186 ms |
| Shortlist | 5 |
| Ambiguity margin | 0,01 |

Kết luận: Phase 3 đạt quality gate local và ở trạng thái **Complete local + staged-ready**. Kết quả này chứng minh pipeline semantic + attribute + reranker phù hợp để rollout có kiểm soát, nhưng không thay thế yêu cầu hoàn thành full reindex/read alias của Phase 2.

## 15. Trạng thái triển khai tại thời điểm báo cáo

### 15.1. Đã hoàn thành

- Contract/code tích hợp FE → BE → dbtservice → Matching Engine đã được ghi nhận ở các checkpoint trước; cần xác nhận branch, migration và deployment liên repo riêng.
- Legacy lexical Top-1 + Top-5.
- Kafka/Kafka Connect local, source registry GR1/GR2 và normalizer.
- Elasticsearch index schema, BM25/kNN/RRF và fallback.
- TEI embedding `8093` và reranker `8094` với model revision cố định.
- Attribute schema v1 và fail-safe validation.
- Phase 3 unit/integration/held-out benchmark có report đã lưu; không chạy lại benchmark/test trong lần cập nhật tài liệu này.
- Online evaluation assignment/exposure/feedback và script báo cáo, mặc định tắt.
- Full reindex local có artifact READY ngày 05/09/2026; chi tiết và giới hạn bên dưới.

### 15.2. Evidence local và phần chưa xác nhận

Checkpoint lịch sử lúc 16:13 ngày 25/08/2026 từng ghi:

- Tiến trình full reindex Java vẫn đang chạy.
- Physical index `material-goods-v1-000002` có `22.815` documents và vẫn tiếp tục tăng.
- Chưa có file `target/full-reindex-watermark.json`.
- Read alias `material-goods-read-v1` chưa tồn tại/được switch.

Snapshot `22.815` không còn là evidence mới nhất. Working tree hiện có `target/full-reindex-watermark.json` ngoài Git: generation `000002`, `status=READY`, hoàn tất **05/09/2026 16:14:12 UTC+7**, GR1 `21.814`, GR2 `32.963`, snapshot/Elasticsearch active count `54.777`. Coordinator ghi report sau L1 barrier, count check và activate read alias; đây là evidence lịch sử local, không chứng minh alias/containers hiện còn healthy hay staged/production đã rollout.

Trong artifact này `L0=L1` trên cả sáu partition, nên chưa có evidence case update đồng thời với full scan. Các Surefire XML ngày 13/10/2026 ghi `90` tests, `0` failure/error, `3` skipped; hai report cũ tháng 8 không được cộng vào một lần chạy mới. Không rerun suite hoặc gọi live hạ tầng trong lần đối chiếu ngày 14/10.

### 15.3. Gate trước khi rollout HYBRID trên môi trường đích

1. Full scan hoàn tất trên tất cả source.
2. Indexer đạt L1 barrier trên mọi partition.
3. Watermark report có `status=READY`.
4. Read alias trỏ đúng physical generation mới.
5. Count/coverage theo source và embedding model hợp lệ.
6. Bật incremental indexer.
7. Chạy shadow/so sánh trên môi trường staged.
8. Hoàn thiện dashboard, alert và security hardening.
9. Sau đó mới chuyển response mode sang `HYBRID`.

## 16. Quy trình vận hành tóm tắt

### 16.1. Lần thiết lập đầu tiên

```text
1. Khởi động Kafka/Connect/UI, Elasticsearch/Kibana và hai TEI service.
2. Bootstrap Kafka topics và Elasticsearch physical index.
3. Enable/preflight SQL Server CDC và đăng ký connectors.
4. Chạy Matching Engine ở LEGACY với CDC normalizer bật.
5. Chạy full reindex bằng process riêng.
6. Xác nhận watermark READY và read alias.
7. Bật indexer để nhận incremental changes.
8. Chuyển SHADOW, kiểm tra metrics/log.
9. Chuyển HYBRID khi rollout gate đạt.
10. BE tiếp tục gọi qua dbtservice/gRPC như contract hiện tại.
```

### 16.2. Những lần chạy sau

Nếu Docker volumes, model revision và physical index vẫn còn:

- Khởi động lại infrastructure containers.
- Kiểm tra connector/task và TEI/Elasticsearch health.
- Chạy Matching Engine với cấu hình cuối cùng.
- Không cần full reindex lại; CDC/indexer tiếp tục từ committed offsets.

Chỉ full reindex lại khi mất Elasticsearch data volume, đổi embedding model/revision, thay mapping không tương thích hoặc chủ động tạo generation mới.

## 17. Bảo mật

- Local Compose đang bind Elasticsearch/Kibana/TEI vào loopback và có thể tắt security để phát triển; cấu hình này không phù hợp production.
- Credential SQL Server, Kafka, Elasticsearch và Hugging Face token phải được đưa vào Secret/Vault/environment injection, không commit vào repository.
- Các credential plaintext đang tồn tại trong file cấu hình môi trường cần được di chuyển khỏi source control và rotate trước khi deploy.
- CDC connector phải dùng dedicated read-only CDC login; không dùng `sa` cho staged/production.
- Cần tách credential admin dùng enable CDC khỏi credential connector runtime.
- Kafka cần ACL/quota/topic namespace riêng; Elasticsearch cần authentication/TLS và quyền index tối thiểu.
- Log/metric không được ghi password, authorization token hoặc dữ liệu chứng từ nhạy cảm.

## 18. Hạn chế và hướng phát triển

### 18.1. Hạn chế hiện tại

- Attribute schema v1 được tối ưu theo benchmark, chưa phải taxonomy hoàn chỉnh cho toàn catalog.
- Legacy chấm toàn bộ catalog tenant nên chi phí tăng tuyến tính theo số VTHH.
- Hybrid phụ thuộc độ đầy đủ/freshness của index; vì vậy read alias và fallback là bắt buộc.
- Dataset benchmark còn hữu hạn; cần tiếp tục bổ sung case thực tế và regression set.
- Local single-node Kafka/Elasticsearch không phản ánh đầy đủ HA/throughput production.
- Score hiện tại không phải calibrated probability.

### 18.2. Hướng phát triển tổng quát

- Hoàn tất Phase 2 staged rollout/full reindex/read alias và observability.
- Triển khai Phase 4 mapping memory/personalization theo thiết kế tại mục 19.
- Chỉ bắt đầu Phase 5 Learning-to-Rank khi feedback và feature logging đủ tin cậy.
- Mở rộng attribute taxonomy dựa trên regression thực tế thay vì thêm rule không có dữ liệu đánh giá.
- Capacity test Kafka/Connect/TEI/Elasticsearch và xây deployment HA cho production.

## 19. Full roadmap Phase 0-5

### 19.1. Trạng thái tổng thể

| Phase | Mục tiêu | Trạng thái hiện tại | Điều kiện để đóng phase |
|---|---|---|---|
| Phase 0 | Kết nối FE/BE/dbtservice/Matching Engine và contract feedback | Code/contract đã có theo checkpoint; deployment liên repo chưa xác nhận lại | Xác nhận branch tích hợp, regression, migration và post-commit delivery trên môi trường đích |
| Phase 1 | Lexical MVP, Top-1/Top-5 và chọn lại | Hoàn thành MVP/runtime | Bổ sung telemetry và benchmark dữ liệu thực để theo dõi lâu dài |
| Phase 2 | CDC/Kafka, Elasticsearch, embedding và rollout semantic index | Local code và watermark READY đã có; staged/production chưa xác nhận | Full reindex có concurrent changes, L1/read alias/coverage, staged hardening và monitoring hoàn tất |
| Phase 3 | Attribute validation và TEI reranking | Complete local + staged-ready | Rollout cùng Phase 2 sau khi index READY |
| Phase 4 | Mapping memory/personalization theo thói quen | Chưa bắt đầu | Memory migration, historical ranking, decay và quality gate pass |
| Phase 5 | Learning-to-Rank từ feedback thật | Chưa bắt đầu | Dataset/feature logging ổn định, model vượt baseline và rollout an toàn |
| Experiment | Online A/B legacy vs full Phase 3 | Framework đã có, disabled mặc định | Tích hợp caller và thu đủ dữ liệu để đánh giá gate; không tự thay global mode |

Thứ tự phụ thuộc:

```text
Phase 0 → Phase 1 → Phase 2 → Phase 3
                    ↓          ↓
             production feedback
                    ↓
                 Phase 4
                    ↓
           đủ dữ liệu có nhãn theo thời gian
                    ↓
                 Phase 5
```

Phase 3 có thể hoàn thành kỹ thuật trước khi Phase 2 rollout xong, nhưng không thể phục vụ hybrid trên dữ liệu thật nếu Phase 2 chưa tạo read alias đầy đủ. Phase 4 cần feedback end-to-end từ Phase 0 và kết quả candidate ổn định từ Phase 1-3. Phase 5 phụ thuộc dữ liệu do Phase 4/feedback logging tích lũy.

### 19.2. Phase 0 — Kết nối end-to-end

Mục tiêu của Phase 0 là giữ nguyên trải nghiệm nghiệp vụ hiện hữu trong khi đưa Matching Engine vào giữa chuỗi dịch vụ:

```text
FE → BE → dbtservice → Matching Engine
```

Phần đã có:

- `Match` và `SubmitFeedback` trong protobuf.
- `matched` và `candidates` cùng nằm trong một kết quả.
- Mỗi candidate giữ toàn bộ các dòng đơn vị tính trong `rows`.
- `CompanyID`, `userId` và routing metadata được truyền xuyên các tầng.
- BE giữ API `POST /api/material-goods/find-all-by-list-name`.
- FE giữ Top-1 cho auto-fill và candidate để mở combo-box chọn lại.
- Candidate được dedupe theo `MaterialGoodsID`; tầng sau không sort lại kết quả engine.

Phần còn phải xác nhận:

- Migration `MaterialGoodsMappingHistory` có mặt trên mọi source DB cần ghi feedback.
- Luồng FE/BE/dbtservice thực sự gọi `SubmitFeedback` sau khi người dùng lưu lựa chọn cuối cùng.
- `presented_candidates` phải chứa đúng danh sách và đúng thứ tự đã hiển thị, không phải danh sách được query lại sau đó.

### 19.3. Phase 1 — Lexical MVP

Phase 1 cung cấp baseline ổn định và fallback độc lập với hạ tầng semantic:

- Normalize, alias expansion, unit normalization và tokenize.
- Exact, Jaccard token-set và fuzzy Levenshtein.
- Candidate union giữ score tốt nhất theo ID.
- Top-1 được pre-fill; vị trí 2-5 là candidates.
- Bind UUID đúng kiểu SQL Server/Hibernate, không convert `uniqueidentifier` thành chuỗi.

Những hạng mục cần tiếp tục duy trì dù Phase 1 đã có MVP:

- Integration test cố định cho `CompanyID` và UUID byte order.
- Telemetry Top-1 score, Top-2 margin, override rate và selected rank.
- Theo dõi catalog size vì chi phí legacy gần `O(descriptions × catalogSize)`.
- Dataset có nhãn từ dữ liệu thật để so sánh mọi phase sau với cùng baseline.

### 19.4. Phase 2 — Data synchronization và semantic retrieval

Phase 2 gồm hai nhánh phải cùng hoàn thành:

1. **Data plane**: SQL Server CDC, Debezium, Kafka, normalizer, indexer, retry/DLQ, full reindex và watermark.
2. **Query plane**: Elasticsearch BM25/kNN, TEI embedding, RRF, feature flags và fallback.

Code local đã có cho cả hai nhánh, nhưng phase chỉ đóng khi:

- CDC bắt đủ bốn bảng trên mọi source đã đăng ký.
- Full reindex không mất thay đổi phát sinh trong snapshot.
- Consumer restart/rebalance không mất dữ liệu; duplicate được xử lý idempotent.
- L1 barrier đạt và read alias switch thành công.
- Semantic retrieval thực sự dùng embedding/vector trên generation đúng model revision.
- Dev/UAT có secret, TLS/ACL, dashboard, alert và retention đủ an toàn.
- Shadow rollout chứng minh coverage, quality và latency trên traffic gần thực tế.

### 19.5. Phase 3 — Attribute validation và reranking

Phase 3 giải quyết hai loại lỗi mà retrieval đơn thuần khó xử lý:

- Candidate gần nghĩa nhưng sai model/màu/quy cách.
- Nhiều candidate đều liên quan nhưng Top-1 cần đánh giá tương quan query-candidate sâu hơn.

Phase đã hoàn thành local với attribute HARD/SOFT validation, exact protection, all-rejected fallback, TEI reranker, circuit breaker và held-out quality gate. Khi rollout, attributes và reranker vẫn phải có flag độc lập để có thể rollback riêng mà không reindex.

### 19.6. Phase 4 — Match theo thói quen và personalization

#### 19.6.1. Mục tiêu nghiệp vụ

Phase 4 học từ lựa chọn cuối cùng của người dùng. Ví dụ cùng mô tả `phí vận chuyển`, Company A thường chọn VTHH `DVVC01`, còn Company B thường chọn `CPVC02`; hoặc cùng Company nhưng một nhà cung cấp cụ thể luôn được map vào một mã riêng.

Memory chỉ là tín hiệu ưu tiên danh sách, không phải lệnh auto-map. Kết quả vẫn là Top-1 + Top-5 `SUGGESTED`, cho phép người dùng đổi lựa chọn.

#### 19.6.2. Nền tảng feedback hiện có

Repository đã có:

- gRPC `SubmitFeedback` nhận `company_id`, `user_id`, `invoice_id`, `external_item_id`, `raw_input`, `selected_material_goods_id` và `presented_candidates`.
- Entity `MaterialGoodsMappingHistory` chứa raw input, material được chọn, selected rank, cờ Top-1 và các score dự kiến.
- Repository ghi lịch sử lựa chọn vào SQL Server theo routed datasource.

Đây mới là nền tảng thu thập dữ liệu, chưa phải historical retriever. Các khoảng trống hiện tại:

- Chưa xác nhận migration history trên mọi DB.
- Caller nghiệp vụ chưa được xác nhận là luôn gửi feedback cuối cùng.
- `PartnerTaxCode` có trong entity nhưng chưa có trong protobuf feedback request.
- `NormalizedInput`, lexical/semantic/habit/final score chưa được điền đầy đủ.
- `WasAutoMatched` hiện đang tạm mirror việc chọn Top-1; Phase 4 phải sửa semantics vì hệ thống không phát auto-match.

#### 19.6.3. Hai lớp lưu trữ đề xuất

Giữ hai bảng có mục đích khác nhau:

1. `MaterialGoodsMappingHistory`: append-only event log cho từng quyết định của người dùng, phục vụ audit và training sau này.
2. `MaterialGoodsMappingMemory`: aggregate/materialized memory để request time lookup nhanh.

Memory key tối thiểu phải chứa tenant/source để không học chéo dữ liệu:

```text
sourceId | companyId | scopeType | scopeValue | normalizedInput | materialGoodsId
```

Trong đó scope có thể là:

- `COMPANY`: thói quen chung của doanh nghiệp.
- `USER`: thói quen của một người dùng trong doanh nghiệp.
- `PARTNER`: thói quen theo nhà cung cấp/khách hàng trong doanh nghiệp.
- `USER_PARTNER`: tín hiệu cụ thể nhất khi đủ dữ liệu.

Memory record dự kiến lưu:

- Selection count và presentation count.
- Lần chọn đầu/cuối.
- Selected rank trung bình và số lần override Top-1.
- Positive/negative evidence khi người dùng chuyển sang candidate khác.
- Frequency score, recency score, decayed habit score.
- Version và thời điểm aggregate gần nhất.

#### 19.6.4. Flow thu thập feedback

```mermaid
sequenceDiagram
    participant U as User
    participant FE as FE
    participant BE as BE/dbtservice
    participant ME as Matching Engine
    participant H as MappingHistory
    participant M as MappingMemory

    ME-->>FE: Top-1 + candidates theo đúng thứ tự
    U->>FE: Giữ Top-1 hoặc chọn candidate khác
    FE->>BE: Lưu lựa chọn cuối cùng
    BE->>ME: SubmitFeedback + presentedCandidates
    ME->>H: Append immutable history event
    H-->>M: Aggregate frequency/recency theo scope
```

Feedback chỉ được ghi khi có hành động nghiệp vụ xác nhận, không ghi việc chỉ mở combo-box hoặc hover candidate như một lựa chọn đúng.

#### 19.6.5. Tính habit score

Một công thức baseline có thể dùng trước Learning-to-Rank:

```text
frequency = log(1 + selectedCount)
recency   = exp(-ln(2) × ageDays / halfLifeDays)
precision = selectedCount / max(1, presentedCount)
habitRaw  = w1 × frequency + w2 × recency + w3 × precision
habitScore = normalize(habitRaw)
```

Half-life và trọng số phải tune trên train/dev. Không dùng raw count đơn thuần vì lựa chọn cũ sẽ thống trị mãi mãi và không phản ánh thói quen đã thay đổi.

Backoff scope được áp dụng từ cụ thể tới tổng quát:

```text
USER_PARTNER → PARTNER/USER → COMPANY → không có memory
```

Scope cụ thể chỉ được dùng khi đạt minimum evidence; nếu dữ liệu quá ít phải backoff để tránh overfit một lần chọn ngẫu nhiên.

#### 19.6.6. Flow ranking có memory

```mermaid
flowchart TD
    Q[Normalized query + context] --> R1[Lexical/BM25 retrieval]
    Q --> R2[Semantic kNN retrieval]
    Q --> R3[Historical memory retrieval]
    R1 --> U[Candidate union/dedupe]
    R2 --> U
    R3 --> U
    U --> X[Exact protection]
    X --> A[Attribute HARD/SOFT validation]
    A --> H[Bounded habit boost]
    H --> RR[Optional TEI reranker]
    RR --> T[Top-1 + Top-5 SUGGESTED]
```

Các constraint bắt buộc:

- Memory không được đưa candidate khác company/source vào shortlist.
- Memory không được override exact code/name chắc chắn.
- Candidate có HARD attribute conflict vẫn bị reject dù được chọn nhiều trong lịch sử.
- Habit boost phải có trần; khi tắt flag, ranking trở về đúng Phase 3 baseline.
- Cold-start không có memory phải cho kết quả giống Phase 3.
- MaterialGoods inactive/tombstone phải bị loại khỏi memory result.

#### 19.6.7. Đồng bộ memory

Có thể bắt đầu bằng aggregate đồng bộ ngay sau `SubmitFeedback` trong cùng source DB, sau đó chuyển sang event-driven khi lưu lượng tăng. Dù dùng cách nào, history event phải được ghi trước và là nguồn audit; memory là dữ liệu dẫn xuất có thể rebuild.

Nếu triển khai event-driven, nên dùng một feedback topic riêng, không trộn với catalog CDC:

```text
material-mapping-feedback-v1
material-mapping-memory-retry-1m-v1
material-mapping-memory-dlq-v1
```

Memory không cần đưa vào Elasticsearch catalog nếu lookup SQL/KV đáp ứng latency; quyết định storage phải dựa trên benchmark cardinality và query pattern. Redis chỉ có thể dùng làm cache dẫn xuất, không phải nguồn dữ liệu duy nhất.

#### 19.6.8. Feature flags và rollout Phase 4

Đề xuất flags:

```text
MATERIAL_MATCHING_FEEDBACK_ENABLED
MATERIAL_MATCHING_MEMORY_WRITE_ENABLED
MATERIAL_MATCHING_MEMORY_READ_ENABLED
MATERIAL_MATCHING_MEMORY_SHADOW_ENABLED
MATERIAL_MATCHING_MEMORY_MAX_BOOST
MATERIAL_MATCHING_MEMORY_MIN_EVIDENCE
MATERIAL_MATCHING_MEMORY_HALF_LIFE_DAYS
```

Rollout:

```text
history write → validate data quality → memory build
→ shadow scoring → compare override/quality
→ bounded boost for a tenant cohort → staged expansion
```

#### 19.6.9. Quality gate Phase 4

- Tenant/source leakage bằng `0`.
- Exact regression bằng `0`.
- HARD constraint override bằng `0`.
- Cold-start regression bằng `0` so với Phase 3.
- Precision@1, MRR@5 và NDCG@5 không thấp hơn Phase 3 trên held-out time split.
- Override rate giảm có ý nghĩa trên cohort đủ feedback.
- Không làm Recall@5 giảm do memory đẩy mất candidate đúng.
- p95 lookup/ranking nằm trong latency budget chung.
- Test decay chứng minh thói quen mới có thể thay thói quen cũ.
- Có công cụ rebuild memory hoàn toàn từ history.

### 19.7. Phase 5 — Learning-to-Rank

Phase 5 chỉ bắt đầu khi Phase 4 đã tạo đủ feedback thật và feature logging ổn định. Không dùng dữ liệu benchmark nhỏ hiện tại để train một model production rồi đánh giá lại trên chính dữ liệu đó.

#### 19.7.1. Dataset

Mỗi training example cần lưu query context, candidate set đã trình bày, candidate được chọn và feature tại đúng thời điểm quyết định. Split train/validation/test theo thời gian và theo invoice/session để tránh rò rỉ cùng một quyết định sang nhiều tập.

Negative samples gồm:

- Candidate đã hiển thị nhưng không được chọn.
- Top-1 bị người dùng override.
- Candidate semantic/lexical mạnh nhưng vi phạm attribute.

Không coi candidate chưa từng được hiển thị là negative chắc chắn.

#### 19.7.2. Feature schema dự kiến

- Exact code/name flags.
- BM25 score và lexical Java score.
- Vector similarity và rank ở semantic branch.
- RRF score, branch ranks và Top-1/Top-2 margin.
- Attribute conflict/penalty theo loại.
- Reranker score.
- Habit frequency/recency/scope/evidence.
- Candidate activity/type và query/catalog diagnostics không chứa dữ liệu nhạy cảm không cần thiết.

Feature schema và model artifact phải được version hóa. Runtime chỉ inference; training chạy offline bằng pipeline riêng.

#### 19.7.3. Baseline và đánh giá

Model phải được so sánh với:

- Phase 1 lexical baseline.
- Phase 3 hybrid + attributes + reranker.
- Phase 4 weighted habit baseline.

Metrics chính: Precision/Accuracy@1, Recall@5, MRR@5, NDCG@5, exact regression, hard-constraint override, override rate và latency. Model chỉ được rollout nếu cải thiện ổn định trên time-based held-out và không làm xấu nhóm cold-start/tenant ít dữ liệu.

#### 19.7.4. Runtime và rollout

- LTR chỉ rerank candidate union hiện có, không tự truy cập catalog ngoài tenant.
- Exact protection và HARD constraints nằm ngoài model hoặc được áp dụng như rule bắt buộc sau model.
- Model có feature flag/version pin và rollback về Phase 4/Phase 3.
- Shadow log phải so sánh thứ hạng model với lựa chọn thật trước khi ảnh hưởng người dùng.
- Không biến LTR score thành xác suất auto-map nếu chưa có một phase riêng được phê duyệt cho quyết định đó.

### 19.8. Definition of Done cho mọi thay đổi ranking

Một thay đổi chỉ được coi là hoàn thành khi:

1. Có unit test và integration test tương ứng.
2. Giữ tenant isolation theo `sourceId + CompanyID`.
3. Không làm mất Top-1/candidates qua protobuf hoặc DTO.
4. Không sort lại candidate ở dbtservice, BE hoặc FE.
5. Có báo cáo so sánh với baseline trên cùng dataset/split.
6. Phân biệt coverage, accuracy, recall và override rate.
7. Có latency/failure/fallback metrics.
8. Có feature flag và đường rollback.
9. Exact regression và hard-constraint override đều bằng `0`.
10. Architecture plan, implementation plan, diagram, verification và báo cáo kỹ thuật được cập nhật đồng bộ.

## 20. Tài liệu và điểm kiểm tra liên quan

- `docs/semantic-search-local-runbook.md`: hướng dẫn chạy local từ đầu đến cuối.
- `docs/material-goods-matching-plan.md`: architecture plan và quyết định thiết kế.
- `docs/material-goods-matching-implementation-plan.md`: trạng thái theo phase.
- `docs/material-goods-matching-system-diagram.md`: sơ đồ runtime, CDC, full reindex và TEI.
- `docs/elasticsearch-hybrid-verification.md`: bằng chứng test/benchmark.
- `infra/kafka/README.md`: Kafka, CDC, connector, retry và DLQ.
- `infra/elasticsearch/README.md`: index, full reindex và query verification.
- `infra/tei/README.md`: embedding/reranker runtime và smoke test.
- `infra/elasticsearch/material-goods-queries.http`: query kiểm tra document, count, alias, BM25 và kNN.

## 21. Kết luận

MVP semantic search đã hoàn thiện về mặt code và chất lượng local: hệ thống kết hợp lexical, vector semantic, attribute validation và reranking nhưng vẫn giữ contract Top-1 + Top-5 `SUGGESTED`. Kiến trúc đồng bộ tách rõ full reindex cho dữ liệu lịch sử và CDC/Kafka cho thay đổi mới, có retry, DLQ, versioning và fallback để tránh làm gián đoạn nghiệp vụ.

Dev hiện mặc định `HYBRID` và local đã có watermark reindex READY ngày 05/09/2026, nhưng không thể suy ra trạng thái staged/production từ cấu hình hoặc artifact lịch sử này. Trên môi trường đích, vẫn phải kiểm chứng full reindex với thay đổi đồng thời, L1/read alias, coverage/freshness, hardening và monitoring; trước khi đủ gate, bootstrap ở `LEGACY` rồi chuyển qua shadow. Online A/B đã có framework nhưng mặc định tắt, cần tích hợp post-commit feedback và dữ liệu thật trước khi kết luận cải thiện cho người dùng.

Sau khi semantic rollout ổn định, Phase 4 sẽ bổ sung match theo thói quen bằng feedback history và memory có decay, tenant scope và bounded boost. Phase 5 mới dùng Learning-to-Rank khi đã có đủ dữ liệu thật. Hai phase này tiếp tục phục vụ mục tiêu xếp danh sách liên quan nhất, không thay đổi quyết định sản phẩm rằng người dùng vẫn là bên xác nhận mapping cuối cùng.
