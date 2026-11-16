# Data Pipeline Explorer

Mở `docs/visualize-data-pipeline.html` bằng trình duyệt. Trang chạy offline bằng các file HTML/CSS/JS cùng thư mục, không cần build hoặc server.

## Cách xem

1. Chọn một trong ba dòng: bút chì exact, bút gel sai màu/ngòi, dầu 0.5L.
2. Tab **Query → Match → Feedback**: bấm từng bước để xem message, kiểu field, cardinality và metadata. Chuyển **LEGACY / HYBRID** để so sánh.
3. Tab **DB → Kafka → Elasticsearch**: xem ba card dữ liệu đặt cạnh nhau; bấm sáu bước bên trái để theo vật tư kỳ vọng từ DB rows qua raw/dirty Kafka, reload aggregate, passage embedding và Elasticsearch document. Mở **Field lineage** để đối chiếu từng field qua các hop.
4. Tab **Bản đồ metadata**: xem field xuất hiện từ đâu, sống ở lớp nào và có được gửi ra response không.
5. **Copy** sao chép JSON của từng khối; **In / lưu PDF** xuất góc nhìn và bước hiện chọn, không xuất toàn bộ các bước ẩn.

## Mức độ thực tế của ví dụ

- Catalog gồm 6 vật tư mock. UUID, đơn vị tính, tài khoản, CDC envelope, LSN, offsets và timestamps đều giả lập.
- `pipeline-examples.js` chứa snapshot features và Top-5 được chạy từ Java hiện tại ngày 2026-10-14: `QueryNormalizer`, `UnitNormalizer`, `AttributeExtractor`, `ExactRetriever`, `TokenSetRetriever`, `FuzzyRetriever`, `CandidateUnionService`. Alias dictionary rỗng; không truy cập database. `attributes.measurements` là logical view gom các getter `getMeasurements(kind)`, không phải cam kết shape Jackson mặc định.
- Ví dụ bút gel thật sự cho Top-1 lexical là `GEL027D` (đỏ, 0.7mm), không phải `GEL027X` (xanh, 0.5mm), trên catalog mock này. Vì vậy visualization không giả định gợi ý luôn đúng.
- HYBRID là kịch bản với branch ranks và BM25/kNN scores giả lập; RRF và attribute-conflict decisions minh họa logic hiện có. Chỉ còn một candidate sau lọc trong các kịch bản nên reranker không chạy; trang vẫn cho xem schema request khi đủ điều kiện.
- Vector passage được tạo synthetic đủ 384 chiều, L2 norm gần 1, để thấy cấu trúc; không phải output TEI/ONNX và không dùng để đánh giá semantic similarity.
- JSON protobuf dùng tên field trong `.proto`, hiển thị defaults tường minh, không phải protobuf wire dump hoặc canonical ProtoJSON.
- Không gọi API, TEI, Elasticsearch, Kafka hoặc database thật; không thêm dependency, không thay đổi code runtime. Mode trên trang không xác nhận trạng thái rollout/deployment.

## Data DB → Kafka → Elasticsearch

- **DB**: snapshot mock gồm 1 row `MaterialGoods`, 2 rows `Unit`, 1 row `MaterialGoodsConvertUnit`. Hiển thị các cột mà aggregate repository đọc và quan hệ foreign key; không giả định đây là toàn bộ schema của các bảng.
- **UUID lineage**: DB/raw CDC dùng UUID theo SQL Server text order; dirty event và Elasticsearch dùng application UUID order. Ví dụ cùng vật tư `00000020-0000-0040-8000-000000000001` ở DB trở thành `20000000-0000-4000-8000-000000000001` sau `SqlServerUuidCodec`.
- **Kafka raw**: hiển thị topic, partition, offset, key và value với `before`, `after`, `source`, `op`, `transaction.id`. Theo cấu hình JsonConverter hiện có, value không có lớp `payload` bọc ngoài. Raw key là ví dụ mock dựa trên primary key.
- **Kafka dirty**: hiển thị ConsumerRecord thứ hai ở `material-goods-dirty-v1`; key là `sourceId|companyId|materialGoodsId`, value có `schemaVersion`, `eventId`, reason và `sourcePosition`. Dirty offset khác raw offset; raw position được bảo toàn trong value.
- **Reload DB**: indexer dùng ID từ dirty để SELECT lại MaterialGoods và JOIN units. Tên/đơn vị không đi thẳng từ dirty sang ES. SQL tại lúc reload có thể mới hơn raw after.
- **Elasticsearch**: xem bulk action metadata, `_source`, full vector synthetic 384 chiều và mapping subset đối chiếu resource. `units`/`sourcePosition` được lưu nhưng có `enabled=false`; `semanticText` không index; vector là `dense_vector` cosine/HNSW. Read/write alias khác physical index; tên physical index chỉ là ví dụ theo dev profile.
- **Field lineage**: bảng đặt cột DB, raw Kafka, dirty Kafka và ES cạnh nhau, chỉ rõ các field được rename, đổi UUID order, reload JOIN hoặc phát sinh ở bước index.

## Các contract quan trọng

- `routing-key` nằm ngoài message, trong gRPC headers; `company_id` nằm trong MatchRequest.
- `MatchResponse.results` là map theo raw description; item trùng mô tả collapse key.
- `matched.rows[]` là nhiều đơn vị của cùng vật tư Top-1; `candidates[]` là các vật tư thay thế.
- Code matching hiện trả `SUGGESTED` ngay cả khi exact score = 1. Confidence không phải calibrated probability.
- Token/vector/attributes/retrieval source không có trong response proto; các trường evaluation phụ thuộc assignment và flags.
- Feedback cần caller giữ invoice/item IDs và thứ tự presented candidates; history hiện đặt `wasAutoMatched=false`.

Danh sách file/method đối chiếu nằm ở cuối trang HTML, mục **Đối chiếu code & giới hạn của visualization**.
