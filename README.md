# Material Goods Matching Engine

Dịch vụ đối chiếu mô tả hàng hóa trên hóa đơn với danh mục vật tư, hàng hóa của doanh nghiệp. Engine kết hợp tìm kiếm từ khóa, tìm kiếm ngữ nghĩa và mô hình mmBERT để đưa ra vật tư phù hợp cùng các ứng viên thay thế, giúp giảm thao tác tìm kiếm và chọn mã hàng khi xử lý hóa đơn.

Engine được xây dựng bằng Java/Spring Boot, nhận yêu cầu từ `dbtservice` qua gRPC. Nhánh `do-an` tập trung vào luồng **ADAPTIVE**: giữ kết quả truy hồi khi đủ điều kiện tin cậy, gọi mmBERT khi cần phân biệt thêm giữa các ứng viên.

## Chức năng chính

- Chuẩn hóa mô tả tiếng Việt, mở rộng tên viết tắt/alias và trích xuất thuộc tính như mã model, dung tích, kích thước, quy cách.
- Truy hồi ứng viên trong phạm vi doanh nghiệp và nguồn dữ liệu, kết hợp BM25 với vector embedding E5 trên Elasticsearch.
- Kiểm tra thuộc tính và dùng `ConfidenceGate` để quyết định giữ kết quả baseline hay chuyển sang mmBERT.
- Trả về vật tư được gợi ý, các ứng viên thay thế và đầy đủ dòng đơn vị tính của từng vật tư.
- Hỗ trợ ghi nhận lựa chọn của người dùng, đồng bộ thay đổi danh mục qua CDC/Kafka và full reindex.

## Luồng đối chiếu trên nhánh `do-an`

1. **Nhận và chuẩn hóa:** gRPC nhận danh sách mô tả, `company_id` và metadata `routing-key`; các mô tả trùng nhau được xử lý một lần.
2. **Truy hồi:** E5 tạo vector cho truy vấn; Elasticsearch tìm theo từ khóa và vector. Kết quả được hợp nhất bằng Reciprocal Rank Fusion (RRF), điều chỉnh theo thuộc tính và bằng chứng nhận dạng sản phẩm để tạo shortlist.
3. **Đánh giá bằng ConfidenceGate:** giữ Top-1 nếu exact nguyên văn duy nhất được xác minh và không có xung đột cứng. Nhánh entropy chỉ giữ baseline khi phân bố Top-5 đủ tập trung, các điều kiện truy hồi và bằng chứng nhận dạng cùng thỏa mãn.
4. **Phân biệt bằng mmBERT:** khi cần phân biệt thêm, Engine gửi shortlist đúng năm ứng viên sang dịch vụ Python độc lập; danh sách thiếu ứng viên hoặc toàn bộ đều xung đột cứng được chuyển sang xem xét lại. Mô hình chọn một trong năm ứng viên hoặc `NONE`; Engine kiểm tra thêm xung đột thuộc tính và tính mơ hồ của kết quả.
5. **Trả gợi ý:** kết quả hợp lệ là `SUGGESTED`; `NONE` hoặc trường hợp cần xem xét lại (`REVIEW`) được trả thành `UNMATCHED`. Với cấu hình `do-an`, thiếu năm ứng viên hoặc lỗi gọi mô hình cũng yêu cầu xem xét lại. Lỗi truy hồi hoặc không có ứng viên vẫn có nhánh fallback về legacy.

Entropy thể hiện mức tập trung của điểm xếp hạng. Trường `confidence` phụ thuộc nhánh xử lý; không nên hiểu là xác suất vật tư được chọn chắc chắn đúng. Engine hiện trả gợi ý để người dùng kiểm tra và xác nhận.

## Công nghệ và cấu hình

| Thành phần | Công nghệ / vai trò |
| --- | --- |
| Dịch vụ Engine | Java 11, Spring Boot 2.5.5, Maven |
| Giao tiếp | gRPC / Protocol Buffers |
| Dữ liệu nghiệp vụ | SQL Server, định tuyến datasource bằng `routing-key` |
| Truy hồi | Elasticsearch 8, BM25, vector search, RRF |
| Embedding | `intfloat/multilingual-e5-small`, vector 384 chiều |
| Joint matcher | mmBERT qua HTTP tới dịch vụ Python `MaterialGoodsMatchingInference` |
| Đồng bộ danh mục | SQL Server CDC, Debezium, Kafka, Elasticsearch indexer |
| Theo dõi | Spring Boot Actuator, Micrometer/Prometheus, log latency và matching trace |

Code hỗ trợ bốn chế độ: `LEGACY` (SQL + exact/Jaccard/Levenshtein), `SHADOW` (so sánh hybrid, trả legacy), `HYBRID` (truy hồi hybrid, có thể bật GTE reranker) và `ADAPTIVE` (baseline + ConfidenceGate + mmBERT).

Khi chạy với Spring profiles `dev,do-an`:

- Mode là `ADAPTIVE`, embedding dùng `local-onnx`, kiểm tra thuộc tính được bật.
- Gate mặc định dùng policy entropy đóng gói trong classpath, với `T=0.05`, `H_max=0.74`, kèm điều kiện bằng chứng truy hồi/nhận dạng.
- mmBERT mặc định ở `http://127.0.0.1:8095`; GTE reranker và online A/B evaluation tắt.
- HTTP của Engine ở `8084`, gRPC ở `9095`; ghi lịch sử matching được bật.

Policy trên được hiệu chỉnh bằng dữ liệu synthetic. Khi đổi catalog, cần đánh giá lại độ phù hợp; có thể chọn policy riêng qua `MATERIAL_DO_AN_GATE_POLICY_FILE`. Cấu hình nguồn nằm trong [application-do-an.yml](src/main/resources/config/application-do-an.yml); biến môi trường và tham số khởi động có thể ghi đè các giá trị này.

## Chạy local

Chuẩn bị JDK 11, cấu hình kết nối SQL Server, Elasticsearch đã có dữ liệu và read alias, model E5 ONNX local, cùng dịch vụ Python mmBERT. Kafka/CDC cần sẵn sàng nếu bật các worker đồng bộ danh mục như cấu hình `dev` hiện tại.

1. Chuẩn bị model và hạ tầng theo [hướng dẫn Elasticsearch](infra/elasticsearch/README.md), [Kafka/CDC](infra/kafka/README.md) và [dịch vụ Python mmBERT](docs/adaptive-matching-runbook.md). Với profile `do-an`, E5 chạy bằng ONNX ngay trong Java; đặt đúng `material-matching.search.embedding.model-directory`.
2. Đảm bảo có hai thư viện nội bộ trong `libs/`: `core-model.jar` được tham chiếu trực tiếp, còn `core-grpc-contract.jar` cần được cài vào Maven local nếu chưa có:

   ```powershell
   .\mvnw.cmd install:install-file '-Dfile=libs/core-grpc-contract.jar' '-DgroupId=com.core' '-DartifactId=grpc-contract' '-Dversion=1.0.0-SNAPSHOT' '-Dpackaging=jar'
   ```

3. Chạy Engine từ thư mục gốc repo:

   ```powershell
   .\mvnw.cmd spring-boot:run '-Dspring-boot.run.profiles=dev,do-an'
   ```

4. Kiểm tra log khởi động có `Matching mode=ADAPTIVE`, `jointMatcherEnabled=true`, `rerankerEnabled=false` và đúng gate policy. Health endpoint của Engine: `http://localhost:8084/management/health`.

`do-an` là **Spring profile**, không phải Maven profile `-Pdo-an`. Profile `dev` tự nạp `adaptive`; thêm `do-an` để áp dụng cấu hình đồ án. Các thư mục `models/` và `benchmark/` được Git ignore, cần chuẩn bị riêng khi chạy model hoặc đánh giá.

## API gRPC

Contract nằm trong [material_matching.proto](src/main/proto/material_matching.proto), gồm hai RPC:

| RPC | Mục đích |
| --- | --- |
| `Match` | Nhận danh sách mô tả và thông tin doanh nghiệp, trả kết quả đối chiếu theo từng mô tả gốc. |
| `SubmitFeedback` | Ghi nhận vật tư người dùng đã chọn và thông tin đánh giá khi được bật. |

Caller gửi metadata `routing-key` để chọn nguồn dữ liệu, ví dụ `133_1`, `133_2`, `200_1` hoặc `200_2` theo cấu hình. `MatchResponse.results` là map theo mô tả gốc, nên các dòng hóa đơn có cùng mô tả dùng chung một kết quả. Một kết quả `SUGGESTED` gồm `matched` Top-1 và tối đa bốn `candidates`; mỗi nhóm chứa các dòng đơn vị tính của cùng một vật tư.

## Cấu trúc repo

```text
src/main/java/.../materialmatchingservice/
  grpc/          Nhận request, định tuyến và dựng response
  query/         Chuẩn hóa mô tả, alias và thuộc tính
  retrieval/     Bộ đối chiếu exact, token set và fuzzy
  search/        Hybrid/ADAPTIVE, ConfidenceGate, model client và indexer
  cdc/           Chuẩn hóa sự kiện thay đổi, retry và DLQ
  habit/         Xử lý và xếp hạng theo lịch sử lựa chọn khi được bật
src/main/proto/   Contract gRPC
src/main/resources/config/  Cấu hình Spring và policy đóng gói
src/test/         Unit test, integration test và các harness đánh giá
infra/           Elasticsearch, Kafka/CDC và TEI
scripts/         Chuẩn bị dữ liệu, replay và tổng hợp kết quả đánh giá
docs/            Tài liệu kiến trúc, vận hành và báo cáo đồ án
```

## Tài liệu liên quan

- [Mục lục tài liệu](docs/README.md)
- [ConfidenceGate cho đồ án](docs/thesis-confidence-gate.md)
- [Chạy ADAPTIVE với Python mmBERT](docs/adaptive-matching-runbook.md)
- [Hợp đồng dữ liệu đầu vào / đầu ra](docs/du-lieu-input-output-hien-trang.md)

Các báo cáo benchmark ghi riêng cấu hình và phạm vi phép đo. Số đo lịch sử gọi mmBERT cho mọi truy vấn đủ năm ứng viên không đại diện cho latency của luồng có ConfidenceGate.
