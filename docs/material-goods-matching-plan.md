# Material Goods Matching — Architecture Plan

> Cập nhật theo code: 2026-10-14
> Tài liệu phân biệt cấu hình source, kết quả benchmark và bằng chứng rollout. Xem [hiện trạng và nguồn evidence](README.md); các tích hợp liên repo cần xác nhận riêng trên môi trường đích.

## 1. Mục tiêu nghiệp vụ

Với mỗi mô tả VTHH trên hóa đơn:

1. Chấm điểm các VTHH đang hoạt động của đúng công ty.
2. Tự động điền VTHH có điểm cao nhất (Top-1).
3. Vẫn hiển thị danh sách Top-K để người dùng chọn lại nếu Top-1 sai.
4. Giữ nguyên khả năng chọn đơn vị tính của VTHH.

Quy ước UX hiện tại:

- `Top-K = 5`: một Top-1 và tối đa bốn candidate thay thế.
- Có candidate thì luôn pre-fill Top-1; không dùng threshold để bỏ auto-fill.
- Chỉ trả `UNMATCHED` khi mô tả rỗng hoặc catalog của công ty rỗng; CompanyID sai định dạng là request lỗi, không phải một kết quả `UNMATCHED`.
- “Auto-fill 100%” là **coverage 100% khi catalog không rỗng**, không phải độ chính xác ngữ nghĩa 100%.

## 2. Trạng thái triển khai hiện tại

| Hạng mục | Trạng thái |
|---|---|
| Material Matching Service độc lập | Đã triển khai |
| gRPC dbtservice → Material Matching Service | Đã triển khai |
| gRPC BE → dbtservice cho luồng tạo chứng từ | Đã triển khai |
| Exact match trên mã và tên | Đã triển khai |
| Token-set/Jaccard trên mã và tên | Đã triển khai |
| Fuzzy/Levenshtein trên mã và tên | Đã triển khai |
| Top-1 auto-fill + Top-5 candidate | Đã triển khai |
| Candidate trong combo-box qua `rawDescription` | Đã triển khai |
| Alias dictionary | Có code; chỉ có tác dụng khi bảng/dữ liệu alias tồn tại |
| Unit normalization và attribute validation | Đã có schema v1, HARD/SOFT validation, exact bypass và all-rejected fallback sau feature flag |
| Feedback vào `MaterialGoodsMappingHistory` | Có code; cần migration DB tương ứng |
| Kafka infrastructure | Local Kafka/Connect/UI `4.0.2` đã chạy; dev/UAT chưa provision; production dùng cluster có sẵn |
| CDC → Kafka catalog synchronization | Đã có topics, connector/scripts, normalizer và indexer cho GR1/GR2; trạng thái connector live phải kiểm tra riêng |
| Elasticsearch hybrid BM25 + kNN + RRF | **Đã triển khai; baseline TEI fail nhưng full Phase 3 đã pass local held-out gate** |
| Elasticsearch | **Đã dựng local `8.19.20`; read alias production chưa switch** |
| Local ONNX `multilingual-e5-small` | **Provider cấu hình thay thế/rollback; không tự fallback từ TEI sang ONNX trong request** |
| TEI embedding | **Provider mặc định của dev tại `8093`; artifact local ghi full reindex READY ngày 05/09/2026, không xác nhận rollout production** |
| TEI reranker | **Dev mặc định bật tại `8094`; shortlist `5`, margin `0,01`; đã pass local benchmark, staged/production chưa xác nhận** |
| Online A/B evaluation | **Đã có assignment, exposure/feedback telemetry và script phân tích; mặc định tắt, chưa có kết quả online thực tế** |
| ML Service tự viết | **Loại khỏi kế hoạch** |
| Learning-to-Rank | **Chưa triển khai** |

## 3. Kiến trúc đang chạy

Các thành phần:

- FE Angular (`200133ebwebfe`): gửi danh sách mô tả để auto-fill và truyền `rawDescription` khi mở combo-box.
- BE ebweb (`200133ebwebbe`): giữ API cho FE, gọi dbtservice qua gRPC và chèn candidate vào kết quả combo-box.
- dbtservice: làm lớp điều phối và chuyển đổi DTO/protobuf.
- Material Matching Service (`MaterialGoodsMatchingEngine`): normalize, chấm điểm, xếp hạng Top-K.
- SQL Server: nguồn dữ liệu thật của `MaterialGoods`, `Unit`, `MaterialGoodsConvertUnit`, alias và feedback.

Đường gọi hiện tại:

```text
FE
  -> BE /api/material-goods/find-all-by-list-name
  -> dbtservice gRPC FindMaterialGoodsByNames
  -> Material Matching Service gRPC Match
  -> SQL Server: lấy candidate pool theo CompanyID
  <- Top-1 + candidate groups
```

Đường gọi trên mô tả nhánh legacy và contract tích hợp. Material Matching Service có feature-flag `LEGACY/SHADOW/HYBRID`, Elasticsearch hybrid retrieval, ONNX provider, TEI embedding, attribute validation và TEI reranker. Profile `dev` hiện mặc định `HYBRID`, embedding/attributes/reranker/indexer/normalizer bật; property class vẫn search tắt/`LEGACY` và production profile chưa bật semantic tường minh. Kiến trúc dùng hai TEI service độc lập, không tự viết ML Service.

Hybrid thành công không cần đọc candidate pool SQL để hydrate unit rows vì document Elasticsearch đã có units. Hybrid lỗi fallback toàn request về SQL/Java; hybrid trả rỗng ở riêng một mô tả thì chỉ mô tả đó fallback. Readiness trong request chỉ kiểm tra read alias tồn tại; watermark, coverage, freshness và model revision phải kiểm chứng riêng khi rollout.

Artifact ngoài Git `target/full-reindex-watermark.json` ghi generation `000002` READY ngày 05/09/2026, tổng `54.777` vật tư active (GR1 `21.814`, GR2 `32.963`). Đây là evidence lịch sử local, không phải xác nhận runtime hiện tại hoặc staged/production.

## 4. Hai luồng phục vụ màn hình

### 4.1. Auto-fill hàng loạt

API FE gọi:

```http
POST /api/material-goods/find-all-by-list-name
Content-Type: application/json

["Mô tả dòng 1", "Mô tả dòng 2"]
```

Contract trả về vẫn tương thích với FE cũ: mỗi phần tử input tương ứng một nhóm `MaterialGoodsDTO` của Top-1, gồm các đơn vị tính của VTHH đó. Candidate không trộn vào response này để tránh FE hiểu candidate là đơn vị tính của Top-1.

Candidate được giữ trong contract nội bộ:

- Matching engine: `InvoiceMatchingResult.matched` + `candidates`.
- dbtservice → BE: `MaterialGoodsGroup.rows` + `MaterialGoodsGroup.candidates`.
- BE vẫn có method cũ chỉ lấy `rows` cho auto-fill và method mới lấy cả match result cho combo-box.

### 4.2. Chọn lại trong combo-box

FE truyền mô tả gốc của đúng dòng:

```html
[option]="{ rawDescription: detail.description }"
```

`combo-box-data.service.ts` forward `rawDescription` vào API generic:

```http
GET /api/combo-box/getAll-page?...&nameCategory=MaterialGoods&rawDescription=...
```

Nhánh `MaterialGoods` ở BE:

1. Lấy danh sách bình thường theo `textSearch`.
2. Gọi matching theo `rawDescription`.
3. Đưa Top-1 lên đầu.
4. Chèn candidate theo đúng thứ tự score.
5. Dedupe theo MaterialGoods ID.
6. Khi người dùng gõ tìm kiếm thật, candidate cũng phải thỏa text đang gõ.

Lần mở đầu combo-box có thể gửi `textSearch` bằng mã Top-1 đã auto-fill. BE nhận diện trường hợp này để vẫn trả đầy đủ candidate thay vì coi đó là một truy vấn tìm kiếm mới.

## 5. Pipeline lexical hiện tại

### 5.1. Candidate pool

Mỗi request lấy toàn bộ VTHH `IsActive = 1` của đúng `CompanyID` một lần, sau đó chấm điểm trong Java cho các mô tả trong request.

UUID phải bind theo Hibernate mapping hiện có:

```java
createNativeQuery(sql, "MaterialGoodsCandidatePoolMapping")
    .setParameter("companyId", companyId);
```

Không chuyển `uniqueidentifier` sang `varchar(36)` rồi bind bằng `UUIDCharType`. SQL Server/Hibernate dùng byte order riêng; làm vậy khiến CompanyID từ JWT không khớp dữ liệu và toàn bộ kết quả trở thành mảng rỗng.

### 5.2. Query processing

Đã có các bước:

1. Bỏ dấu câu không cần thiết, gộp khoảng trắng.
2. Chuyển không dấu/lowercase cho lexical processing.
3. Alias expansion theo công ty nếu có dữ liệu `MaterialAlias`.
4. Chuẩn hóa một số đơn vị: lít → ml, kg → g, `phi N` → `DN`.
5. Tokenize.
6. Trích xuất sơ bộ weight, volume, diameter.

Phase 3 đã thêm `MaterialAttributeValidator`: conflict chắc chắn có thể HARD reject, khác biệt quy cách/feature dùng SOFT penalty, còn thuộc tính thiếu không bị suy diễn thành conflict. Exact code/name được bypass và nếu mọi candidate bị reject thì engine fallback về ranking gốc.

### 5.3. Scoring

Ba retriever thuần Java chạy trên cả `MaterialGoodsCode` và `MaterialGoodsName`:

1. Exact normalized match: `score = 1.0` nếu mã hoặc tên khớp tuyệt đối sau normalize.
2. Token-set similarity:

   ```text
   Jaccard(A, B) = |A ∩ B| / |A ∪ B|
   ```

3. Fuzzy similarity:

   ```text
   score = 1 - LevenshteinDistance(a, b) / max(length(a), length(b))
   ```

Với mỗi retriever, score của candidate là giá trị lớn hơn giữa mã và tên. Candidate Union dedupe theo MaterialGoods ID và giữ **score lớn nhất** trong ba retriever; hiện chưa dùng weighted sum.

### 5.4. Ranking và Top-K

Thứ tự:

1. Score giảm dần.
2. `MaterialGoodsCode` tăng dần, không phân biệt hoa thường, để tie-break ổn định.
3. MaterialGoods ID tăng dần nếu vẫn hòa.

Kết quả lấy năm VTHH đầu tiên:

- phần tử 1 → `matched`/Top-1;
- phần tử 2–5 → `candidates`.

Tất cả VTHH trong pool đều được chấm điểm, kể cả score bằng 0. Vì vậy catalog không rỗng thì luôn có Top-1. Đây là chủ đích để đạt coverage auto-fill 100%, nhưng cũng có thể tạo candidate không liên quan khi query rất lạ.

### 5.5. Status hiện tại

Matching engine hiện trả:

- `SUGGESTED`: có ít nhất một candidate; Top-1 vẫn được pre-fill.
- `UNMATCHED`: mô tả rỗng hoặc candidate pool rỗng.

Engine chủ đích giữ `SUGGESTED` cho mọi kết quả có candidate. Không dùng confidence để auto-map hoặc cắt danh sách; score chỉ dùng nội bộ để xếp Top-1 + Top-K và không cần truyền xuyên combo-box proto.

## 6. Phạm vi và giới hạn

Hệ thống hiện tại là **lexical search**, không phải semantic search.

Làm tốt:

- cùng mã/tên sau normalize;
- khác hoa thường, dấu tiếng Việt hoặc dấu câu;
- đảo thứ tự token;
- typo nhỏ;
- mã hàng xuất hiện trong mô tả.

Chưa xử lý tốt:

- hai cụm từ khác nhau nhưng cùng nghĩa;
- tên thương mại và tên phổ thông nếu chưa có alias;
- quan hệ ngữ nghĩa theo ngành hàng;
- candidate giống chữ nhưng sai model, kích thước, dung tích hoặc thuộc tính quan trọng;
- ranking theo lịch sử lựa chọn của từng công ty/người dùng.

Chi phí hiện tại gần `O(numberOfDescriptions × catalogSize)`. Phù hợp MVP/catalog vừa; cần benchmark trước khi mở rộng catalog lớn.

## 7. Verification hiện có

Đã kiểm tra bằng đúng CompanyID/request thực tế:

- Matching engine: mỗi mô tả thử nghiệm trả một Top-1 và bốn candidate.
- dbtservice gRPC: giữ nguyên một nhóm Top-1 và bốn candidate groups.
- Replay API 172 mô tả: `172` kết quả có dữ liệu, `0` kết quả rỗng.
- Combo-box với `rawDescription=Album`: trả năm item, `Album` đứng đầu.
- Chín unit test cho Exact, Token-set, Fuzzy và Candidate Union chạy thành công.

Các kiểm tra trên xác nhận coverage và contract; chưa phải benchmark Precision@1 hay đánh giá semantic quality.

## 8. Đồng bộ semantic đã triển khai và điều kiện rollout

Semantic retrieval và pipeline local đã có code/benchmark. Các mục dưới đây mô tả kiến trúc và điều kiện vận hành, không đồng nghĩa mọi môi trường đã rollout. Đồng bộ incremental dùng **CDC + Kafka consumer**, không dùng Transactional Outbox và không dùng Redis làm transaction orchestrator. Local Kafka/Connect/UI đã được dựng từ source control; dev/UAT phải được xác nhận/provision độc lập trước khi kiểm thử production-like.

### 8.1. Quyết định đồng bộ dữ liệu

Các ràng buộc đã chốt:

- Không cần đồng bộ atomic giữa SQL Server và search/vector index.
- Không yêu cầu real-time tuyệt đối; eventual consistency là đủ.
- Search document có thể phụ thuộc nhiều bảng như `MaterialGoods`, `Unit`, `MaterialGoodsConvertUnit`.
- Production phát sinh dữ liệu lớn và liên tục trong lúc full reindex.
- Cần xác định được last committed batch và watermark cho từng nguồn.
- Có nhiều DB cluster và có thể có backend DB dị biệt.

### 8.2. Hạ tầng Kafka theo môi trường

Kafka không phải dependency có sẵn ở mọi môi trường:

- **Production**: đã có Kafka cluster dùng chung; Phase 2 chỉ onboarding namespace/topic, ACL, quota, Kafka Connect/CDC connector và dashboard cho Matching Engine.
- **Local**: đã dựng một KRaft combined node bằng Docker Compose, persistent volume, Kafka Connect và Kafka UI; Phase 2.3 đã nối live GR1/GR2 và Phase 2.4 normalizer đã pass staged probe.
- **Dev/UAT**: phải provision cluster riêng từ đầu; không kết nối ngược vào production. Tối thiểu phải có KRaft broker/controller, persistent storage, Kafka Connect cài CDC plugin, topic nội bộ của Connect, raw/normalized/retry/DLQ topics và monitoring.
- **Production-like UAT**: topology, replication factor, `min.insync.replicas`, authentication và retention phải gần production đủ để test restart, rebalance, replay và broker failure.

Kafka broker đơn lẻ chưa tạo thành CDC pipeline. SQL Server phải enable CDC ở database/table; Kafka Connect + Debezium (hoặc connector tương đương đã được duyệt) chịu trách nhiệm snapshot, đọc LSN và publish raw change events. Mỗi môi trường có bootstrap servers, credentials, cluster ID và topic prefix riêng qua configuration/secret; không hardcode địa chỉ production trong source code.

Deliverable local trong `infra/kafka/` đã có Docker Compose, hai-source connector template/config, topic bootstrap, health check, CDC preflight/staged probe, normalizer retry/DLQ replay và runbook. Dev/UAT vẫn là deliverable chưa hoàn thành, không phải giả định đầu vào.

CDC phù hợp hơn polling theo `UpdatedDate` vì CDC cung cấp commit position thật của nguồn như LSN/WAL/binlog. Timestamp hoặc `rowversion` không phải commit watermark an toàn: một transaction bắt đầu trước nhưng commit muộn có thể bị bỏ qua sau khi job đã nâng watermark.

Redis không nằm trong data plane. Kafka đã cung cấp topic, partition, consumer group, offset, replay, backpressure, retry và DLQ. Redis chỉ được cân nhắc nếu sau này cần cache/rate-limit ngắn hạn; không giữ source offset hoặc indexing watermark.

### 8.3. Topic topology

Raw CDC topic giữ format theo connector/source, ví dụ:

```text
cdc.<sourceId>.<database>.dbo.MaterialGoods
cdc.<sourceId>.<database>.dbo.MaterialGoodsConvertUnit
cdc.<sourceId>.<database>.dbo.Unit
cdc.<sourceId>.<database>.dbo.MaterialAlias
```

`sourceId` xác định cluster/database vật lý. Với backend khác SQL Server, connector vẫn phát raw event riêng nhưng normalizer phải chuyển về một canonical envelope chung.

Change normalizer đọc raw CDC topics và phát aggregate key vào topic:

```text
material-goods-dirty-v1
material-alias-dirty-v1
```

Key bắt buộc:

```text
sourceId | companyId | materialGoodsId
```

Value tối thiểu:

```json
{
  "sourceId": "sqlserver-prod-01/easybooks200",
  "companyId": "...",
  "materialGoodsId": "...",
  "reason": "MATERIAL_GOODS_UPDATED",
  "sourcePosition": "...",
  "occurredAt": "..."
}
```

Hai dirty topic bật log compaction. Catalog dùng key `sourceId|companyId|materialGoodsId`; alias dùng `sourceId|GLOBAL|alias` hoặc `sourceId|companyId|alias`. Alias thay đổi cache/query expansion, không làm dirty toàn bộ catalog.

### 8.4. Eventual consistency giữa nhiều bảng

Normalizer ánh xạ thay đổi về MaterialGoods ID:

- `MaterialGoods` thay đổi → phát chính ID đó.
- `MaterialGoodsConvertUnit` thay đổi → phát `MaterialGoodsID` liên quan.
- `Unit` thay đổi → tìm các MaterialGoods đang dùng Unit đó và phát dirty event theo batch.
- `MaterialAlias` thay đổi → phát alias dirty theo scope global/company, không fan-out MaterialGoods.

Indexer consumer debounce/coalesce dirty keys, sau đó đọc lại aggregate hiện tại từ source DB. Nếu VTHH còn active thì build document, tạo embedding và upsert index; nếu đã xóa/inactive thì upsert tombstone `isActive=false` bằng external version, không xóa vật lý document. Query luôn lọc `isActive=true`. Không cần cố ghép payload của nhiều row event thành một transaction nghiệp vụ.

### 8.5. Consumer và khả năng scale

Hai consumer group logic:

```text
material-change-normalizer-v1
material-search-indexer-v1
```

Partition key dùng `sourceId + companyId + materialGoodsId` để các thay đổi của cùng một aggregate vào cùng partition. Số instance indexer có thể scale ngang tới số partition. Indexer xử lý micro-batch để batch reload aggregate, batch embedding và bulk upsert search index.

Retry/DLQ topics dự kiến:

```text
material-goods-index-retry-1m-v1
material-goods-index-retry-10m-v1
material-goods-index-dlq-v1
```

Normalizer đã triển khai riêng ba tầng retry và DLQ:

```text
material-change-normalizer-retry-1m-v1
material-change-normalizer-retry-10m-v1
material-change-normalizer-retry-1h-v1
material-change-normalizer-dlq-v1
```

Consumer không commit raw/retry offset trước khi dirty event, retry envelope hoặc poison DLQ được Kafka ACK. Lỗi transient sau ba retry nhanh đi qua `1m → 10m → 1h`; tầng `1h` tiếp tục quay vòng. Lỗi lập trình/unknown lưu bản sao diagnostic, pause đúng partition và không commit qua offset lỗi. Vì retry chỉ mang identity của raw record và downstream reload DB hiện tại, event retry cũ không ghi trạng thái snapshot cũ đè lên event mới.

### 8.6. Watermark và last committed batch

Có ba lớp tiến độ khác nhau:

1. **Source capture watermark**: LSN/WAL/binlog mà CDC connector đã đọc.
2. **Kafka indexing watermark**: committed offset của `material-search-indexer-v1` theo topic-partition.
3. **Snapshot barrier**: vector offset của tất cả source/topic-partition tại mốc kết thúc full reindex.

Không dùng một global watermark cho nhiều DB cluster độc lập. Trạng thái phải là vector watermark dạng:

```json
{
  "sqlserver-prod-01/db-a": "LSN-10045",
  "sqlserver-prod-02/db-b": "LSN-88321",
  "postgres-prod-01/db-c": "WAL-51/A230"
}
```

Consumer chỉ commit Kafka offset B sau khi toàn bộ batch `A..B` đã reload, embedding và upsert/delete index thành công hoặc đã được chuyển thành công sang retry/DLQ. Nếu crash trước commit, batch được chạy lại; index operation phải idempotent theo document key `sourceId + companyId + materialGoodsId` và không cho source position cũ ghi đè version mới.

### 8.7. Full reindex khi production vẫn thay đổi

Quy trình không khóa production:

1. Khởi động CDC và ghi nhận vector offset `L0`.
2. Full scan catalog hiện tại và build index.
3. CDC tiếp tục ghi các thay đổi từ `L0` vào Kafka.
4. Khi snapshot xong, ghi nhận barrier `L1`.
5. Indexer replay từ `L0` đến khi committed offsets đạt `L1`.
6. Đánh dấu source `caught-up` rồi tiếp tục consume bình thường.

Kafka retention phải lớn hơn thời gian full reindex tối đa cộng thời gian outage dự kiến và safety margin.

### 8.8. Semantic retrieval sau khi có dữ liệu đồng bộ

1. TEI embedding tạo vector cho mô tả và VTHH.
2. Vector kNN retrieval để bổ sung candidate ngữ nghĩa.
3. Hợp nhất lexical candidate và semantic candidate.
4. Attribute validation trước rerank.
5. TEI reranker chấm lại shortlist nếu benchmark chứng minh có lợi.
6. Giữ nguyên nguyên tắc Top-1 auto-fill + Top-K cho người dùng sửa.

Elasticsearch `8.19.20` và `intfloat/multilingual-e5-small` ONNX 384 chiều đã được triển khai local làm baseline. Benchmark held-out hiện đạt Accuracy@1 `94,12%`, Recall@5 `98,69%`, batch 153 query `3,599s`, warmed p95 single-query `1,092s`; chưa đạt gate `94,77%` và `500ms`. Khi chuyển sang TEI phải chạy lại cùng benchmark, full reindex bằng đúng model revision và chỉ được bật `hybrid` nếu quality gate pass.

Semantic không thay thế lexical. Pipeline đích phải hybrid để exact code/name vẫn thắng khi có bằng chứng mạnh.

## 9. Metrics cần theo dõi

- Coverage: tỷ lệ dòng có Top-1.
- Precision@1: tỷ lệ Top-1 đúng.
- Recall@5: đáp án đúng có nằm trong Top-5 hay không.
- Override rate: tỷ lệ người dùng đổi Top-1.
- Candidate selection rank: người dùng chọn hạng mấy.
- Latency p50/p95 theo số mô tả và kích thước catalog.
- Tỷ lệ query có Top-1 score bằng 0 hoặc score rất thấp.

Coverage 100% không được dùng thay cho Precision@1.

## 10. Nguyên tắc thay đổi tiếp theo

1. Không sửa logic lõi của shared combo-box nếu có thể giải quyết ở API generic.
2. Luôn giữ Top-1 và candidate trong cùng kết quả matching, không chạy hai thuật toán độc lập.
3. Giữ thứ tự candidate do engine quyết định; các tầng sau không sort lại.
4. Dedupe theo MaterialGoods ID, không theo tên/mã.
5. CompanyID phải đi xuyên suốt và bind bằng Hibernate UUID mapping hiện có.
6. Không tuyên bố semantic search cho tới khi có embedding/vector retrieval chạy thật.
7. Mọi thay đổi ranking phải có test và được đo trên tập query có nhãn.

## 11. Baseline Hybrid MVP đã triển khai

Pipeline local hiện tại vẫn dùng ONNX trong process:

```text
SQL Server → Debezium → Kafka raw → material-change-normalizer-v1
           → material-goods-dirty-v1 → material-search-indexer-v1
           → reload aggregate → local ONNX passage embedding → Elasticsearch

Request → QueryProcessor/alias expansion → local ONNX query embedding
        → BM25 Top-50 + kNN Top-50 → RRF(k=60) → exact override → Top-1/Top-5
```

Indexer không lưu snapshot `before/after` vào dirty event; nó luôn reload trạng thái hiện tại. Delete/inactive/company move được ghi tombstone `isActive=false`. Snapshot dùng external version `1`, live Kafka record dùng `dirtyOffset+2`; cùng document key luôn giữ partition vì không tăng partition count tại chỗ.

Mode rollout:

- `legacy`: trả kết quả SQL/Java; là default của property class và mode bootstrap an toàn, không còn là default profile `dev`;
- `shadow`: chạy hybrid để so sánh nhưng vẫn trả legacy;
- `hybrid`: chỉ bật sau full reindex READY và quality gate pass.

Baseline TEI embedding ngày 2026-08-22 chưa đạt gate. Ngày 2026-08-24, Phase 3 đã khóa shortlist `5`, ambiguity margin `0,01` trên dev và pass held-out `queries-test.json`: Accuracy@1 `96,08%`, Recall@5 `98,69%`, MRR@5 `97,22%`, NDCG@5 `97,60%`, exact regression `0`, p95 `71 ms`, batch `5.186 ms`. Đây là report closed-set synthetic local, không phải accuracy/latency production. Dev hiện đã chọn `HYBRID`; môi trường mới vẫn phải hoàn tất full reindex/read alias và kiểm chứng staged trước rollout.

## 12. Kiến trúc inference đích với TEI

Không tạo Remote ML Service riêng. Dùng hai TEI deployment độc lập:

| Service | Model ban đầu | Vai trò |
|---|---|---|
| `tei-embedding` (`8093`) | `intfloat/multilingual-e5-small` | Batch passage embedding cho indexer và query embedding cho request |
| `tei-reranker` (`8094`, Phase 3) | `Alibaba-NLP/gte-multilingual-reranker-base` | Cross-encoder rerank shortlist sau RRF và attribute validation |

Pipeline đích:

```text
SQL Server → CDC/Kafka → Indexer → TEI embedding → Elasticsearch

Request → QueryProcessor → TEI embedding
        → BM25 + kNN → RRF → attribute validation
        → TEI reranker trên Top-N → exact override → Top-1/Top-5
```

Quy tắc triển khai:

1. Hai TEI service chạy container riêng, scale và rollback độc lập.
2. Pin TEI image bằng immutable digest và pin model bằng Hugging Face commit SHA; không dùng `latest` hoặc `main`.
3. `TeiEmbeddingProvider` thay `LocalOnnxEmbeddingProvider` qua interface `EmbeddingProvider` hiện có.
4. Indexer gọi TEI theo batch tối đa 32; lỗi timeout/network đi vào retry hiện có và không commit Kafka offset sớm.
5. Query embedding lỗi thì fallback Elasticsearch lexical-only hoặc legacy; reranker lỗi thì giữ nguyên thứ tự RRF/exact hiện có.
6. Embedding request luôn dùng prefix `query:`/`passage:` và `normalize=true`.
7. Thay embedding model hoặc revision phải tạo Elasticsearch generation mới, full reindex, benchmark rồi atomic-switch alias.
8. Thay riêng reranker không cần reindex nhưng phải chạy evaluation và rollout bằng feature flag.
9. Fine-tuned model phải được merge đầy đủ, push lên Hugging Face repository, pin revision và phục vụ lại bằng TEI; TEI chỉ inference, không thực hiện training.
10. Chỉ gỡ ONNX Runtime/DJL và model artifact local sau khi TEI pass parity, accuracy, latency, fallback và staged full-reindex test.

## 13. Online A/B evaluation đã triển khai

Đây là experiment tạm thời trên roadmap Phase 0–5, không phải Phase 6 và không tự hoàn tất rollout Phase 2.

- `MatchRequest.experiment_key` ổn định theo invoice/draft; assignment dùng SHA-256 có salt trên experiment/source/company/key, mặc định treatment 50%.
- Control phục vụ legacy, treatment phục vụ full Phase 3 hybrid, không đổi global mode. Nếu readiness ban đầu fail thì không gán experiment; lỗi/empty hybrid sau đó tạo treatment fallback.
- Response bổ sung `evaluation_exposure_id` và `evaluation_required`; không trả variant cho client. Mỗi mô tả trùng nhau trong cùng request dùng chung result/exposure.
- Caller gửi `feedback_event_id`, rating `CORRECT/INCORRECT`, selected ID và presented IDs qua `SubmitFeedback` sau commit chứng từ.
- JSONL/stdout chỉ chứa hash HMAC cho dữ liệu định danh nhạy cảm; SQL history vẫn lưu dữ liệu nghiệp vụ. Exposure/dedup cache chỉ ở memory, không chia sẻ giữa instance.
- Report phân tích intent-to-treat; cần ít nhất 14 ngày, 1.000 dòng non-exact và 100 invoice mỗi variant, cùng gate uplift/fallback/latency. Chưa có report online thực tế chứng minh đạt gate.

Chi tiết contract, readiness, kill switch, cache và ý nghĩa ACK nằm trong [online evaluation](online-semantic-search-evaluation.md). Tích hợp FE/BE/dbtservice và post-commit delivery phải xác nhận riêng; code Engine không chứng minh UI hay deployment của repo khác đã hoàn tất.
