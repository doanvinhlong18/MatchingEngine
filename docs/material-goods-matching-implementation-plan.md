# Material Goods Matching — Implementation Plan

> Cập nhật: 2026-08-20
> Đây là checklist thực thi. Kiến trúc và thuật toán chi tiết nằm trong `material-goods-matching-plan.md`.

## 1. Trạng thái tổng quan

| Phase | Phạm vi | Trạng thái |
|---|---|---|
| 0 | Service, gRPC contracts, nối BE/dbtservice/FE | Hoàn thành phần code chính |
| 1 | Lexical matching + Top-1/Top-5 + chọn lại | Hoàn thành MVP và đã test runtime |
| 2 | Dựng Kafka non-production + CDC catalog sync + semantic/vector index | Phase 2.2a local infrastructure và runtime smoke test đã hoàn thành; live SQL CDC, dev/UAT và các bước sau chưa bắt đầu |
| 3 | Attribute validation + hybrid reranking | Chưa bắt đầu |
| 4 | Mapping memory/personalization | Chưa bắt đầu |
| 5 | Learning-to-Rank | Chưa bắt đầu |

Trạng thái chính xác hiện tại: **lexical-only**. Kafka chỉ có ở production và chưa tham gia runtime matching. Repository đã có bộ dựng Kafka/Kafka Connect local tại `infra/kafka`, pin Kafka broker/Connect runtime `4.0.2` và Debezium SQL Server plugin `3.2.6.Final`; runtime smoke test local đã pass; kết nối SQL Server CDC thật, dev/UAT, security và monitoring vẫn chưa hoàn thành.

## 2. Phase 0 — Kết nối end-to-end

### 2.1. Material Matching Service

- [x] Tạo service Spring Boot độc lập `MaterialGoodsMatchingEngine`.
- [x] Định nghĩa `material_matching.proto` với `Match` và `SubmitFeedback`.
- [x] Trả `matched` và danh sách `candidates` trong cùng `InvoiceMatchingResult`.
- [x] Giữ tất cả đơn vị tính của từng VTHH trong `rows`.
- [x] Nhận routing key qua gRPC metadata.
- [x] Thêm entity/repository ghi `MaterialGoodsMappingHistory`.
- [ ] Xác nhận migration `MaterialGoodsMappingHistory` đã được áp dụng trên mọi DB môi trường cần chạy feedback.

### 2.2. dbtservice

- [x] Thêm gRPC client gọi Material Matching Service.
- [x] Giữ candidates trong `MaterialGoodsMatchingGrpcClientImpl.toMatchResult()`.
- [x] Đổi `SyncInvoiceService.findMaterialGoodsByNames()` trả `List<MaterialGoodsMatchResult>`.
- [x] Thêm `material_goods_lookup.proto`.
- [x] Thêm `MaterialGoodsLookupGrpcService.FindMaterialGoodsByNames` trên port gRPC hiện có.
- [x] Map Top-1 vào `MaterialGoodsGroup.rows` và Top-K thay thế vào `MaterialGoodsGroup.candidates`.
- [x] Forward `companyId`, `userId`, `group` và `typeApp` đúng context.

### 2.3. BE ebweb

- [x] Thêm `MaterialGoodsMatchingClient` gọi dbtservice qua gRPC.
- [x] Giữ method cũ trả Top-1 cho luồng auto-fill hiện hữu.
- [x] Thêm method trả cả `matched + candidates` cho combo-box.
- [x] Route `POST /api/material-goods/find-all-by-list-name` sang matching pipeline.
- [x] Truyền `rawDescription` qua chuỗi `UtilsResource → UtilService → UtilsRepository`.
- [x] Nhánh `MaterialGoods` trong `UtilsRepositoryImpl` chèn Top-1 và candidate lên đầu.
- [x] Dedupe theo MaterialGoods ID.
- [x] Nhận diện lần mở combo-box khi `textSearch` bằng mã Top-1.
- [x] Khi người dùng gõ tìm kiếm thật, lọc candidate theo text đó.

### 2.4. FE Angular

- [x] Bỏ exact `localeCompare` làm mất kết quả matching ở luồng auto-fill.
- [x] Giữ mapping kết quả theo đúng index input.
- [x] Truyền `[option]="{ rawDescription: detail.description }"` tại màn tạo nhiều chứng từ.
- [x] Forward `rawDescription` trong `combo-box-data.service.ts`.
- [x] Không sửa logic lõi của shared `combo-box-v2`.

### 2.5. Exit criteria Phase 0

- [x] FE → BE → dbtservice → Material Matching Service chạy end-to-end.
- [x] CompanyID và routing metadata đi đúng qua các service.
- [x] Response giữ đúng số lượng/thứ tự mô tả đầu vào.
- [x] Top-1 vẫn tương thích với FE cũ; candidate không bị hiểu nhầm là đơn vị tính.

## 3. Phase 1 — Lexical MVP

### 3.1. Query processing

- [x] Normalize dấu câu và khoảng trắng.
- [x] Tạo lexical key không dấu, không phân biệt hoa thường.
- [x] Tokenize.
- [x] Unit normalization cơ bản: lít/ml, kg/g, `phi`/`D`.
- [x] Attribute extraction cơ bản: weight, volume, diameter.
- [x] Alias expansion theo company.
- [ ] Bảo đảm migration và dữ liệu `MaterialAlias` có mặt ở môi trường cần dùng; không đánh dấu alias là hoạt động thực tế nếu bảng rỗng/chưa migrate.

### 3.2. Retrieval và ranking

- [x] Exact normalized match trên cả code và name.
- [x] Token-set/Jaccard trên cả code và name.
- [x] Fuzzy normalized Levenshtein trên cả code và name.
- [x] Chấm điểm mọi VTHH trong candidate pool, kể cả score 0.
- [x] Candidate Union dedupe theo ID và giữ score lớn nhất.
- [x] Sort score giảm dần với tie-break ổn định theo code rồi ID.
- [x] `Top-K = 5`.
- [x] Top-1 luôn được pre-fill khi catalog không rỗng.
- [x] Phần tử 2–5 được trả làm candidate để chọn lại.
- [x] Không thêm score vào combo-box proto; các tầng sau giữ nguyên thứ tự engine trả về.

### 3.3. SQL và UUID correctness

- [x] Lấy candidate pool theo `CompanyID` và `IsActive = 1`.
- [x] Bulk resolve đơn vị tính cho shortlist ID.
- [x] Dùng named result mapping `MaterialGoodsCandidatePoolMapping`.
- [x] Dùng named result mapping `MaterialGoodsUnitRowMapping`.
- [x] Bind `UUID` trực tiếp bằng Hibernate mapping hiện có.
- [x] Loại bỏ cách `CONVERT(uniqueidentifier AS varchar)` + `UUIDCharType`; cách này làm đảo byte CompanyID trong request thật.

### 3.4. Verification đã chạy

- [x] Unit test `ExactRetriever`.
- [x] Unit test `TokenSetRetriever`.
- [x] Unit test `FuzzyRetriever`.
- [x] Unit test `CandidateUnionService`.
- [x] Tổng cộng chín test targeted pass.
- [x] Gọi trực tiếp matching engine bằng CompanyID thật: Top-1 + bốn candidate.
- [x] Gọi trực tiếp dbtservice gRPC: giữ đúng Top-1 + bốn candidate groups.
- [x] Replay request API 172 mô tả: `172 non-empty`, `0 empty`.
- [x] Gọi combo-box với `rawDescription=Album`: năm item, `Album` ở vị trí đầu.

### 3.5. Việc còn lại của Phase 1

- [ ] Tạo tập query có nhãn đúng/sai từ dữ liệu thực tế.
- [ ] Đo Precision@1, Recall@5, override rate và latency p95.
- [ ] Thêm test integration cố định cho CompanyID/UUID byte order.
- [ ] Thêm telemetry cho Top-1 score, Top-2 margin và số lần người dùng đổi candidate.
- [ ] Đánh giá giới hạn catalog trước khi tối ưu, vì hiện chấm điểm Java gần `O(descriptions × catalogSize)`.

Phase 1 được xem là hoàn thành về **coverage và chức năng UI**, chưa được xem là đạt chất lượng semantic.

## 4. Phase 2 — CDC + Kafka synchronization và semantic retrieval (chưa triển khai)

### 4.1. Điều kiện bắt đầu

- [ ] Có tập benchmark có nhãn và baseline lexical.
- [ ] Chốt yêu cầu Precision@1, Recall@5, latency và tài nguyên.
- [ ] Benchmark model tiếng Việt/multilingual; không mặc định BGE-M3 là lựa chọn cuối cùng chỉ vì đã ghi trong thiết kế cũ.
- [ ] Chốt search/vector engine sau benchmark vận hành.
- [ ] Kiểm kê từng source DB: engine/version, cluster/database ID, bảng cần capture và CDC connector đã có hay chưa.
- [ ] Chốt retention Kafka lớn hơn thời gian full reindex tối đa + outage window + safety margin.

### 4.2. Dựng Kafka infrastructure cho local/dev/UAT

- [x] Pin Kafka broker/Connect runtime `4.0.2` và Debezium SQL Server plugin `3.2.6.Final`; build custom image với archive checksum, không dùng tag `latest` hoặc tag minor trôi nổi.
- [x] Tạo `infra/kafka/docker-compose.yml` cho local: một KRaft combined node, persistent volume, internal/external listeners và health check.
- [ ] Tạo cluster dev/UAT riêng; tuyệt đối không dùng bootstrap server, credential hoặc topic production để phát triển/test.
- [ ] Với UAT production-like, chốt số broker/controller, replication factor, `min.insync.replicas`, disk sizing và failure scenario cần test.
- [x] Dựng Kafka Connect local từ `apache/kafka:4.0.2` và cài đúng Debezium SQL Server plugin `3.2.6.Final`.
- [x] Dựng Kafbat Kafka UI `v1.5.0` tại `http://localhost:8081`, nối cả broker và Kafka Connect local.
- [x] Tạo ba Connect internal topics local (`config`, `offset`, `status`) với replication factor `1`.
- [ ] Enable SQL Server CDC ở database và từng bảng nguồn; xác nhận SQL Server Agent/capture job, quyền đọc change table và retention CDC.
- [x] Tạo script idempotent bootstrap raw, dirty, retry, DLQ, schema-history và smoke-test topics; broker local tắt auto topic creation.
- [ ] Cấu hình SASL/SSL, ACL và secret cho shared dev/UAT; plaintext chỉ được phép trong local network cô lập.
- [ ] Expose JMX/metrics và dashboard cho broker health, under-replicated partitions, disk, Connect task status và consumer lag.
- [ ] Tách cấu hình `local`, `dev`, `uat`, `prod`: bootstrap servers, cluster ID, topic prefix, credentials và retention không hardcode trong code.
- [x] Viết local runbook và script start/stop, topic bootstrap, connector registration và produce-consume smoke test; stop mặc định giữ persistent volume.
- [x] Runtime smoke test local pass: broker/Connect `4.0.2`, plugin `3.2.6.Final`, Kafka UI `v1.5.0`, topic bootstrap, produce-consume và restart persistence; bằng chứng tại `infra/kafka/VERIFICATION.md`.
- [ ] Production không cần dựng lại cluster, nhưng vẫn cần request namespace/topic, ACL/quota, Connect deployment và monitoring riêng cho Matching Engine.

### 4.3. CDC source và raw topics

- [ ] Sau khi Kafka/Kafka Connect của môi trường sẵn sàng, enable và cấu hình CDC connector cho từng DB cluster; không dựng thêm Redis/Outbox data plane.
- [ ] Capture tối thiểu `MaterialGoods`, `MaterialGoodsConvertUnit`, `Unit`.
- [ ] Tạo hoặc xác nhận raw topics theo convention:

  ```text
  cdc.<sourceId>.dbo.MaterialGoods
  cdc.<sourceId>.dbo.MaterialGoodsConvertUnit
  cdc.<sourceId>.dbo.Unit
  ```

- [ ] Chuẩn hóa metadata từ backend dị biệt thành canonical fields: `sourceId`, database/table, primary key, operation, source position, transaction ID và commit time nếu connector cung cấp.
- [ ] Theo dõi source capture watermark riêng theo LSN/WAL/binlog; không dùng `UpdatedDate` hoặc Redis offset làm commit watermark.

### 4.4. Change normalizer và aggregate dirty topic

- [ ] Tạo consumer group `material-change-normalizer-v1` đọc raw CDC topics.
- [ ] Tạo compacted topic `material-goods-dirty-v1`.
- [ ] Dùng key `sourceId|companyId|materialGoodsId` để giữ ordering theo aggregate.
- [ ] Map `MaterialGoods` change về chính MaterialGoods ID.
- [ ] Map `MaterialGoodsConvertUnit` change về MaterialGoods ID liên quan.
- [ ] Khi `Unit` thay đổi, tìm các MaterialGoods đang dùng Unit và fan-out dirty event theo batch.
- [ ] Event chỉ biểu diễn “aggregate cần build lại”; không cố mang toàn bộ search document qua raw CDC payload.

### 4.5. Search indexer consumer

- [ ] Tạo consumer group `material-search-indexer-v1` đọc `material-goods-dirty-v1`.
- [ ] Debounce/coalesce nhiều dirty event của cùng aggregate.
- [ ] Reload trạng thái hiện tại của `MaterialGoods + Unit + ConvertUnit` từ đúng source DB.
- [ ] Nếu VTHH active: build document, batch embedding và bulk upsert search index.
- [ ] Nếu VTHH đã xóa/inactive: delete document.
- [ ] Document key là `sourceId + companyId + materialGoodsId`.
- [ ] Lưu `sourcePosition`/version trong document để event cũ không ghi đè trạng thái mới.
- [ ] Chỉ commit Kafka offset sau khi batch đã xử lý thành công hoặc publish thành công sang retry/DLQ.
- [ ] Xử lý at-least-once và idempotent; không xây distributed transaction giữa Kafka, embedding service và search index.

### 4.6. Retry, DLQ và observability

- [ ] Tạo retry/DLQ topics:

  ```text
  material-goods-index-retry-1m-v1
  material-goods-index-retry-10m-v1
  material-goods-index-dlq-v1
  ```

- [ ] Dashboard source connector lag, consumer lag, retry count, DLQ count và thời gian từ DB commit tới indexed.
- [ ] Alert khi CDC source sắp vượt log retention hoặc consumer lag vượt Kafka retention safety window.
- [ ] Scale indexer theo partition; số instance active không vượt số partition.

### 4.7. Full reindex và watermark

- [ ] Khởi động CDC trước và ghi vector source/Kafka offset `L0`.
- [ ] Full scan catalog hiện tại bằng keyset pagination; production không bị khóa.
- [ ] Trong lúc snapshot, CDC tiếp tục giữ các thay đổi từ `L0` trong Kafka.
- [ ] Khi snapshot xong, ghi vector barrier `L1` cho mọi source/topic-partition.
- [ ] Replay từ `L0` đến khi indexing consumer committed offsets đạt `L1`.
- [ ] Chỉ đánh dấu source `caught-up` khi mọi partition đạt barrier.
- [ ] Không tạo một global watermark giả cho nhiều DB cluster; lưu vector watermark theo source/topic-partition.
- [ ] Nếu connector hỗ trợ initial/incremental snapshot phù hợp thì benchmark trước khi tự viết full-reindex coordinator.

### 4.8. Semantic retrieval và ranking

- [ ] Search index cho code, name, normalized text và vector.
- [ ] Embedding service hỗ trợ batch.
- [ ] Semantic retriever dùng vector kNN.
- [ ] Circuit breaker/timeout và fallback về lexical khi semantic unavailable.
- [ ] Union lexical và semantic candidates theo MaterialGoods ID.
- [ ] Exact code/name vẫn phải có ưu tiên mạnh.
- [ ] Không thay đổi contract Top-1 + Top-K của FE/BE/dbtservice.
- [ ] Đánh giá A/B với lexical baseline trước khi bật cho người dùng thật.

### 4.9. Exit criteria Phase 2

- [ ] Local/dev/UAT Kafka + Kafka Connect được dựng lại từ source-controlled config và pass smoke test mà không dùng production.
- [ ] CDC bắt được thay đổi của cả ba bảng trên mọi source DB đã đăng ký.
- [ ] Full reindex + replay đạt barrier mà không mất thay đổi phát sinh trong lúc snapshot.
- [ ] Consumer restart/rebalance không tạo mất dữ liệu; duplicate được xử lý idempotent.
- [ ] Không còn Transactional Outbox hoặc Redis transaction orchestration trong thiết kế đồng bộ catalog.
- [ ] Semantic retrieval thực sự chạy bằng embedding/vector search.
- [ ] Các case “khác chữ nhưng cùng nghĩa” cải thiện có đo lường.
- [ ] Precision@1/Recall@5 tốt hơn baseline và latency trong giới hạn.
- [ ] Không gọi hệ thống là semantic search trước khi các tiêu chí trên đạt.

## 5. Phase 3 — Attribute validation và reranking

- [ ] Chuẩn hóa schema attribute theo nhóm VTHH.
- [ ] HARD reject cho thuộc tính không thể tương thích.
- [ ] SOFT penalty cho khác biệt có thể chấp nhận.
- [ ] Chạy validator trước neural reranker.
- [ ] Chỉ thêm cross-encoder nếu benchmark chứng minh cải thiện đủ lớn.
- [ ] Phân tầng `AUTO_MATCHED`/`SUGGESTED` bằng confidence model đã hiệu chỉnh.

Hiện tại engine chỉ trả `SUGGESTED` khi có candidate; Top-1 vẫn được pre-fill.

## 6. Phase 4 — Mapping memory/personalization

- [ ] Hoàn thiện migration `MaterialGoodsMappingMemory`.
- [ ] Ghi nhận lựa chọn cuối cùng và candidate đã trình bày.
- [ ] Tính frequency, recency và confidence theo company/user/partner.
- [ ] Historical retriever không được override hard business constraints.
- [ ] Có cơ chế decay khi thói quen thay đổi.

## 7. Phase 5 — Learning-to-Rank

Chỉ bắt đầu khi có đủ feedback thật và feature logging ổn định.

- [ ] Xây tập train/validation không rò rỉ theo thời gian.
- [ ] So sánh với lexical/hybrid weighted baseline.
- [ ] Đo Precision@1, Recall@5, MRR/NDCG và override rate.
- [ ] Rollout có feature flag và rollback.

## 8. Definition of Done cho mọi thay đổi ranking

Một thay đổi chỉ được coi là xong khi:

1. Có unit/integration test phù hợp.
2. Giữ đúng tenant isolation theo CompanyID.
3. Không làm mất Top-1 hoặc candidates qua bất kỳ hop protobuf/DTO nào.
4. Không sort lại candidate ở dbtservice/BE/FE.
5. Có số liệu so sánh với baseline trên cùng tập query.
6. Phân biệt rõ coverage với accuracy.
7. Tài liệu plan, implementation plan và diagram được cập nhật cùng lúc.
