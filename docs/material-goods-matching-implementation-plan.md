# Material Goods Matching — Implementation Plan

> Cập nhật theo code: 2026-10-14
> Đây là checklist thực thi. Kiến trúc và thuật toán chi tiết nằm trong `material-goods-matching-plan.md`. [Hiện trạng/evidence](README.md) tách riêng code, artifact local và rollout; các checkpoint tháng 8 bên dưới là lịch sử.

## 1. Trạng thái tổng quan

| Phase | Phạm vi | Trạng thái |
|---|---|---|
| 0 | Service, gRPC contracts, nối BE/dbtservice/FE | Hoàn thành phần code chính |
| 1 | Lexical matching + Top-1/Top-5 + chọn lại | Hoàn thành MVP và đã test runtime |
| 2 | Kafka/CDC + semantic/vector index + TEI embedding | Code local đã có; baseline TEI đơn lẻ fail gate nhưng full Phase 3 pass; artifact local ghi reindex READY ngày 05/09/2026, staged/production chưa xác nhận |
| 3 | Attribute validation + TEI reranking | **Hoàn thành local + staged-ready**; dev tuning và held-out quality gate đã pass với shortlist `5`, margin `0,01` |
| 4 | Mapping memory/personalization | Chưa bắt đầu |
| 5 | Learning-to-Rank | Chưa bắt đầu |
| Experiment | Online A/B legacy vs Phase 3 hybrid | Assignment/exposure/feedback/report đã có; mặc định tắt, chưa có kết quả online thực tế |

Profile `dev` hiện mặc định **HYBRID**, TEI embedding, attributes/reranker/indexer/normalizer bật. Property class mặc định search tắt/`LEGACY`; production profile chưa bật semantic tường minh. Full Phase 3 pass held-out gate không thay thế gate dữ liệu và hardening của từng môi trường. Hybrid lỗi fallback toàn request; riêng query không có hybrid candidate fallback từng dòng. Readiness runtime chỉ kiểm tra read alias tồn tại.

Các dấu `[x]` ở Phase 0 liên repo là checkpoint code/integration đã ghi nhận trước đây, không chứng minh branch hiện hành hoặc deployment của BE/dbtservice/FE. Cần xác nhận lại trên môi trường đích trước khi kết luận end-to-end hoàn tất.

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

## 4. Phase 2 — CDC + Kafka synchronization và semantic retrieval (đang triển khai)

### 4.1. Điều kiện bắt đầu

- [x] Có benchmark closed-set synthetic `875` vật tư, train/dev/test `556/166/153`, ground truth sinh có kiểm soát và baseline lexical; không thay thế nhãn production do con người xác nhận.
- [x] Có quality gate local Accuracy@1/Recall@5/exact/MRR/NDCG, p95/batch latency và CPU/RAM limits trong Compose.
- [x] Benchmark `multilingual-e5-small` bằng ONNX/TEI và full Phase 3; không mặc định BGE-M3 là model cuối cùng.
- [x] Chọn Elasticsearch `8.19.20` cho BM25/kNN/RRF local, có report benchmark.
- [x] Có registry hai physical SQL Server source GR1/GR2 và connector capture bốn bảng; routing 133/200 dùng chung source tương ứng.
- [ ] Xác nhận inventory/version/quyền CDC, capacity và SLA/quality gate trên môi trường staged/production đích.
- [ ] Chốt retention Kafka lớn hơn thời gian full reindex tối đa + outage window + safety margin.

### 4.2. Dựng Kafka infrastructure cho local/dev/UAT

- [x] Pin Kafka broker/Connect runtime `4.0.2` và Debezium SQL Server plugin `3.2.6.Final`; build custom image với archive checksum, không dùng tag `latest` hoặc tag minor trôi nổi.
- [x] Tạo `infra/kafka/docker-compose.yml` cho local: một KRaft combined node, persistent volume, internal/external listeners và health check.
- [ ] Tạo cluster dev/UAT riêng; tuyệt đối không dùng bootstrap server, credential hoặc topic production để phát triển/test.
- [ ] Với UAT production-like, chốt số broker/controller, replication factor, `min.insync.replicas`, disk sizing và failure scenario cần test.
- [x] Dựng Kafka Connect local từ `apache/kafka:4.0.2` và cài đúng Debezium SQL Server plugin `3.2.6.Final`.
- [x] Dựng Kafbat Kafka UI `v1.5.0` tại `http://localhost:8081`, nối cả broker và Kafka Connect local.
- [x] Tạo ba Connect internal topics local (`config`, `offset`, `status`) với replication factor `1`.
- [x] Viết script idempotent enable/preflight CDC cho bốn bảng, kiểm tra Agent/PK và quyền dedicated reader; live execution trên hai DB đã pass nhưng hiện vẫn dùng `sa` tạm.
- [x] Tạo script idempotent bootstrap raw, dirty, retry, DLQ, schema-history và smoke-test topics; broker local tắt auto topic creation.
- [ ] Cấu hình SASL/SSL, ACL và secret cho shared dev/UAT; plaintext chỉ được phép trong local network cô lập.
- [ ] Expose JMX/metrics và dashboard cho broker health, under-replicated partitions, disk, Connect task status và consumer lag.
- [ ] Tách cấu hình `local`, `dev`, `uat`, `prod`: bootstrap servers, cluster ID, topic prefix, credentials và retention không hardcode trong code.
- [x] Viết local runbook và script start/stop, topic bootstrap, connector registration và produce-consume smoke test; stop mặc định giữ persistent volume.
- [x] Runtime smoke test local pass: broker/Connect `4.0.2`, plugin `3.2.6.Final`, Kafka UI `v1.5.0`, topic bootstrap, produce-consume và restart persistence; bằng chứng tại `infra/kafka/VERIFICATION.md`.
- [ ] Production không cần dựng lại cluster, nhưng vẫn cần request namespace/topic, ACL/quota, Connect deployment và monitoring riêng cho Matching Engine.

### 4.3. CDC source và raw topics

- [x] Khai báo hai physical source `eb99-gr1/EB99_GR1` và `eb99-gr2/EB99_GR2`; không nhân connector theo routing 133/200 khi cùng physical database.
- [x] Tạo connector template `snapshot.mode=no_data`, raw envelope, transaction metadata, không tombstone; capture `MaterialGoods`, `MaterialGoodsConvertUnit`, `Unit`, `MaterialAlias`.
- [x] Tạo idempotent raw/schema-history topics local theo tên Debezium thực tế:

  ```text
  cdc.<sourceId>.<database>.dbo.MaterialGoods
  cdc.<sourceId>.<database>.dbo.MaterialGoodsConvertUnit
  cdc.<sourceId>.<database>.dbo.Unit
  cdc.<sourceId>.<database>.dbo.MaterialAlias
  ```

- [x] Viết registration/status scripts cho hai connector và probe synthetic tenant có exact-ID cleanup.
- [x] Viết verifier raw event cho `c/u/d`, `before/after`, primary key, `change_lsn`, `commit_lsn`, transaction ID và commit timestamp.
- [x] Đăng ký live connector GR1 và GR2; cả hai connector/task đều `RUNNING`, schema history và heartbeat hoạt động sau khi sửa topic policy.
- [x] Migrate `dbo.MaterialAlias`, enable table-level CDC cho bốn bảng trên cả hai DB và pass synthetic `c/u/d` probe trên GR1/GR2; connector đang dùng `sa` tạm, dedicated reader vẫn là security follow-up.
- [x] Chuẩn hóa raw metadata thành canonical dirty event `schemaVersion=1`, giữ `change_lsn`, `commit_lsn`, transaction và raw topic/partition/offset; không unwrap tại connector.
- [ ] Theo dõi source capture watermark riêng theo LSN/WAL/binlog; không dùng `UpdatedDate` hoặc Redis offset làm commit watermark.

### 4.4. Change normalizer và aggregate dirty topic

- [x] Tạo consumer group `material-change-normalizer-v1` đọc đúng tám raw CDC topics từ source registry; sáu worker, mỗi worker sở hữu một `KafkaConsumer`.
- [x] Bootstrap compacted topics `material-goods-dirty-v1` và `material-alias-dirty-v1`, ba retry topic và DLQ retention vô hạn.
- [x] Dùng key `sourceId|companyId|materialGoodsId` để giữ ordering theo aggregate.
- [x] Map `MaterialGoods` change; đổi `CompanyID` phát removal scope cũ và upsert scope mới.
- [x] Map `MaterialGoodsConvertUnit` về cả parent cũ/mới; parent đã mất là no-op có metric.
- [x] Khi `Unit` thay đổi, tìm cả main/convert unit và fan-out bằng keyset page 500, không lọc `IsActive`.
- [x] Map `MaterialAlias` sang key global/company; update đổi alias/scope phát removal key cũ và upsert key mới.
- [x] Dirty event chỉ mang aggregate identity, reason và source position; indexer sau này luôn reload trạng thái DB hiện tại.
- [x] Manual commit offset sau dirty/retry/poison-DLQ ACK; publish/commit lỗi sẽ replay, unknown exception lưu diagnostic rồi pause partition không commit.
- [x] Retry transient theo `1s/5s/15s → 1m → 10m → 1h`, tầng 1h quay vòng; có CLI DLQ replay dry-run mặc định.
- [x] Unit test parser/mapping/offset semantics và integration test Java client `4.0.2` với broker `apache/kafka:4.0.2` đã pass.
- [x] Staged probe GR1/GR2 phát đủ material/convert-unit/unit/alias dirty reason, source position hợp lệ và không để lại `CDC_PROBE_`.

### 4.5. Search indexer consumer

- [x] Tạo consumer group `material-search-indexer-v1` đọc `material-goods-dirty-v1`.
- [x] Coalesce dirty event cùng aggregate trong poll batch.
- [x] Reload trạng thái hiện tại của `MaterialGoods + Unit + ConvertUnit` từ đúng source DB.
- [x] Nếu VTHH active: build document, tạo embedding và bulk upsert; full scan embedding theo batch, incremental service hiện index từng aggregate.
- [x] Nếu VTHH đã xóa/inactive: upsert tombstone `isActive=false`, không xóa vật lý document.
- [x] Document key là `sourceId + companyId + materialGoodsId`.
- [x] Lưu source position; external version snapshot `1`, dirty record `offset+2`, `external_gte` chống ghi đè bởi version cũ.
- [x] Chỉ commit Kafka offset sau khi xử lý thành công hoặc publish thành công sang retry/DLQ.
- [x] Xử lý at-least-once và idempotent; không xây distributed transaction giữa Kafka, embedding service và search index.
- [ ] Kiểm chứng restart/rebalance và thay đổi đồng thời trên môi trường staged đích.

### 4.6. Retry, DLQ và observability

- [x] Tạo retry/DLQ topics và replay CLI dry-run mặc định:

  ```text
  material-goods-index-retry-1m-v1
  material-goods-index-retry-10m-v1
  material-goods-index-retry-1h-v1
  material-goods-index-dlq-v1
  ```

- [ ] Dashboard source connector lag, consumer lag, retry count, DLQ count và thời gian từ DB commit tới indexed.
- [ ] Alert khi CDC source sắp vượt log retention hoặc consumer lag vượt Kafka retention safety window.
- [x] Cấu hình worker concurrency theo partition; default dev `6` raw workers và `3` retry workers.
- [ ] Capacity test và xác nhận scale/rebalance trên hạ tầng đích; concurrency config không thay thế evidence scale.

### 4.7. Full reindex và watermark

- [x] Có `FullReindexRunner/Coordinator` CLI-only, dry-run mặc định; script dùng port HTTP/gRPC ngẫu nhiên và tắt normalizer của process reindex.
- [x] Capture vector Kafka end offsets `L0` trước scan; CDC/normalizer bên ngoài phải chạy sẵn.
- [x] Full scan bằng keyset pagination, page size `500`, snapshot external version `1`.
- [x] Capture vector Kafka barrier `L1` sau scan và chờ committed offsets của indexer trên mọi partition đạt barrier.
- [x] Kiểm tra active count toàn index/từng source, activate read alias rồi ghi report `READY`; đây không phải kiểm chứng coverage chính xác từng tenant.
- [x] Có artifact local READY ngày 05/09/2026 cho generation `000002`: GR1 `21.814`, GR2 `32.963`, tổng `54.777` active documents; file `target/full-reindex-watermark.json` ngoài Git.
- [ ] Kiểm chứng staged với insert/update/delete đồng thời. Artifact local hiện có `L0=L1`, chưa chứng minh case này.
- [ ] Lưu evidence rollout môi trường đích; không dùng watermark lịch sử để khẳng định alias hiện vẫn đúng/healthy.

### 4.8. Semantic retrieval và ranking

- [x] Search index local cho code, name, normalized text và vector.
- [x] ONNX baseline hỗ trợ batch embedding.
- [x] Semantic retriever dùng vector kNN.
- [x] Có fallback về lexical/legacy khi Elasticsearch hoặc embedding unavailable.
- [x] Union lexical và semantic candidates theo MaterialGoods ID bằng RRF.
- [x] Exact code/name có ưu tiên mạnh.
- [x] Không thay đổi contract Top-1 + Top-K của FE/BE/dbtservice.
- [x] Thêm TEI embedding runtime; baseline TEI đơn lẻ fail gate, full Phase 3 pass local gate. Dev đã dùng TEI/HYBRID; staged/production chưa xác nhận.
- [ ] Đánh giá shadow với lexical baseline trước khi bật cho người dùng thật.

### 4.9. Phase 2.9 — Chuyển embedding sang TEI

- [x] Tạo `infra/tei` với TEI CPU `1.9.3` pin Linux AMD64 digest; không dùng `latest`.
- [x] Tạo service `tei-embedding` riêng, local port `8093`, model `intfloat/multilingual-e5-small` và revision Hugging Face cố định.
- [x] Persistent model cache, health/readiness check, giới hạn CPU/RAM và smoke-test script.
- [x] Thêm `TeiEmbeddingProvider` gọi TEI batch endpoint với timeout, HTTP connection pool và response dimension validation.
- [x] Chọn provider bằng config `local-onnx|tei`; dev mặc định `tei`, property class mặc định `local-onnx`. Không tự chuyển provider khi TEI lỗi.
- [x] Giữ đúng prefix `query:`/`passage:`, `normalize=true`, batch tối đa 32 và vector 384 chiều.
- [x] Golden-vector parity test giữa ONNX baseline và TEI trên mô tả tiếng Việt đạt cosine tối thiểu `0,995`.
- [x] Indexer coi TEI timeout/network/408/429/5xx là transient, publish retry bền vững rồi mới commit source offset.
- [x] Request embedding lỗi thì chạy Elasticsearch lexical-only hoặc fallback legacy; không trả request lỗi chỉ vì TEI unavailable.
- [x] Chạy lại held-out benchmark bằng TEI: Accuracy@1 `94,12%`, Recall@5 `98,69%`, p95 `1.152 ms`, batch `5.885 ms`; quality gate fail.
- [x] Profile dev chọn generation `000002` và TEI pinned revision; có artifact local full reindex READY. Watermark không lưu model revision, cần xác minh metadata/vector khi rollout môi trường mới.
- [ ] Kiểm chứng rollout staged với cùng model revision, coverage/freshness, shadow và quality gate trước khi bật cho người dùng thật.
- [ ] Chỉ gỡ ONNX Runtime, DJL tokenizer và model artifact local sau khi TEI rollout ổn định.

### 4.10. Exit criteria Phase 2

- [ ] Local/dev/UAT Kafka + Kafka Connect được dựng lại từ source-controlled config và pass smoke test mà không dùng production.
- [ ] CDC bắt được thay đổi của cả bốn bảng trên mọi source DB đã đăng ký.
- [ ] Full reindex + replay đạt barrier mà không mất thay đổi phát sinh trong lúc snapshot.
- [ ] Consumer restart/rebalance không tạo mất dữ liệu; duplicate được xử lý idempotent.
- [ ] Không còn Transactional Outbox hoặc Redis transaction orchestration trong thiết kế đồng bộ catalog.
- [x] Semantic retrieval thực sự có embedding/vector search trong code và local benchmark.
- [x] Có so sánh baseline/attributes/reranker/full Phase 3 trên closed-set benchmark; chưa thay thế evaluation open-set thực tế.
- [x] Full Phase 3 đạt Accuracy@1/Recall@5, exact, latency, MRR/NDCG gate local.
- [ ] TEI embedding deployment, fallback, retry, observability và full reindex đã pass ở môi trường staged.
- [ ] Không tuyên bố production-ready trước khi gate staged, dữ liệu thật, hardening và observability đạt.

## 5. Phase 3 — Attribute validation và TEI reranking

- [x] Chuẩn hóa schema attribute v1 theo benchmark: model, màu, count, mass/volume/length/tip/diameter và product family ưu tiên nhóm regression.
- [x] HARD reject chỉ khi query và candidate đều có thuộc tính chắc chắn nhưng không tương thích.
- [x] SOFT penalty có giới hạn cho quy cách/feature; thiếu thuộc tính không tạo conflict và all-rejected fallback về ranking gốc.
- [x] Tạo TEI service `tei-reranker` riêng, local port `8094`, không dùng chung process với embedding.
- [x] Pin `Alibaba-NLP/gte-multilingual-reranker-base` bằng Hugging Face revision cố định.
- [x] Thêm `TeiRerankerClient` và batch rerank shortlist Top-N sau RRF/attribute validation.
- [x] Chạy validator trước TEI cross-encoder reranker.
- [x] Exact code/name hard evidence không bị neural score làm regression.
- [x] Reranker timeout/network/408/429/5xx/invalid response/circuit-open giữ nguyên thứ tự RRF/attribute, không làm hỏng request.
- [x] Đo accuracy, MRR/NDCG, p95 và batch latency trên dev/held-out; full Phase 3 pass gate và không thấp hơn TEI baseline về MRR@5/NDCG@5.
- [x] Thêm concurrency, circuit breaker cửa sổ 20/minimum 10/failure 50%/open 30s/half-open 3, metrics và feature flag độc lập với `tei-embedding`.
- [x] Giữ nguyên contract `SUGGESTED`: luôn trả Top-1 + Top-K liên quan nhất; Phase 3 không dùng confidence để auto-map hoặc ẩn candidate.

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

## 9. Checkpoint Phase 2.5–2.8 — 2026-08-21

> Checkpoint lịch sử, không phải cấu hình/trạng thái rollout hiện tại. Xem mục 1 và 12.

| Hạng mục | Trạng thái local | Ghi chú |
|---|---|---|
| Elasticsearch/Kibana `8.19.20` | Done | Compose, persistent volume, health, index mapping và alias scripts đã chạy |
| Local ONNX embedding baseline | Done | E5-small revision/checksum cố định, query/passage prefix, mean pooling + L2, batch 32 |
| TEI embedding migration | Implemented, not rolled out | `tei-embedding` port 8093; smoke/parity/benchmark đã pass kỹ thuật, quality gate vẫn fail nên chưa full reindex/switch |
| TEI reranker | Done local, not rolled out | `tei-reranker` port 8094; shortlist `5`, ambiguity margin `0,01`; validator trước rerank, circuit breaker, fail-open và live benchmark đã pass |
| Custom ML Service | Removed | Không tự xây inference service; fine-tuned models được publish lên Hugging Face và serve bằng TEI |
| `material-search-indexer-v1` | Implemented | Coalesce theo aggregate, tombstone, external version, retry/DLQ/manual commit; staged GR1/GR2 chưa chạy |
| Full reindex L0/L1 | Implemented | CLI-only, keyset 500, snapshot version 1, vector barrier, atomic alias; chưa execute với DB thật |
| Hybrid request path | Implemented | `legacy/shadow/hybrid`, BM25 + kNN + RRF, exact override, fallback toàn request |
| Held-out benchmark | Executed | 153 query; report đã ghi trong `benchmark/reports/v1` |
| Phase 2 TEI baseline gate | Fail | Accuracy@1 `94,12%`; chưa dùng baseline TEI đơn lẻ để bật `hybrid` |
| Phase 3 local held-out gate | Pass | Accuracy@1 `96,08%`, Recall@5 `98,69%`, p95 `71 ms`, batch `5.186 ms`; rollout vẫn chờ Phase 2 staged full reindex |
| Dev/UAT hardening | Pending | Security, TLS/secrets, dashboard/alert, production onboarding |

Phase 2.5–2.8 được coi là **technical MVP local bằng ONNX**, không phải rollout hybrid hoàn tất. Phase 2.9 chuyển embedding sang TEI phải pass parity, benchmark và staged full reindex. Chỉ đánh dấu response `hybrid` hoàn thành sau khi report có `qualityGatePassed=true` và staged full reindex/CDC/TEI pass.

## 10. Checkpoint Phase 2.9 — 2026-08-22

> Checkpoint lịch sử của baseline TEI; không ghi đè kết quả full Phase 3 hoặc default dev hiện tại.

| Hạng mục | Kết quả |
|---|---|
| TEI runtime | CPU `1.9.3`, immutable digest, model revision cố định, healthy tại `127.0.0.1:8093` |
| Java integration | `TeiEmbeddingProvider`, config `local-onnx|tei`, explicit prefix/normalize, batch/dimension validation |
| Failure semantics | Search lexical fallback; indexer retry bền vững cho network/timeout/408/429/5xx |
| Tests | 6 unit tests embedding pass; TEI↔ONNX parity tiếng Việt pass cosine `>=0,995`; Compose và live smoke pass |
| Held-out | 875 catalog, 153 query, Accuracy@1 `94,12%`, Recall@5 `98,69%`, p95 `1.152 ms`, batch `5.885 ms` |
| Rollout decision | `qualityGatePassed=false`; giữ `legacy`, chưa full reindex catalog thật, chưa switch read alias, chưa gỡ ONNX |

## 11. Checkpoint Phase 3 hoàn thành local — 2026-08-24

> Checkpoint lịch sử. Default dev và evidence reindex local đã được cập nhật tại mục 1 và 12.

| Hạng mục | Kết quả |
|---|---|
| Attribute schema v1 | Generic measurements/model/color/count và product-family rules theo regression của benchmark dev |
| Validation semantics | HARD conflict khi hai phía đều biết; SOFT penalty capped; exact bypass; all-rejected fallback |
| TEI reranker client | Pinned service `8094`, per-query fallback, index restoration, timeout/network/HTTP/invalid-response handling |
| Circuit breaker | Window 20, minimum 10, failure rate 50%, open 30s, half-open 3; có metrics transition/rejection |
| Pipeline tests | Validator-before-reranker, exact protection, penalty reorder, all-rejected fallback, failure giữ ranking và Top-5 |
| Automated verification | 30 targeted tests: 0 failure/error, 1 conditional skip; full suite 70 test: 0 failure/error, 3 opt-in/conditional skip |
| Benchmark tooling | Bốn mode baseline/attributes/reranker/phase3; grid chính `5/10/20 × 0.05/0.10/0.20`, fallback latency `5 × 0.005/0.01/0.02`; chọn config chỉ trong nhóm pass gate |
| Dev tuning | Khóa shortlist `5`, ambiguity margin `0,01`: Accuracy@1 `97,59%`, Recall@5 `98,80%`, MRR@5 `98,19%`, NDCG@5 `98,35%`, p95 `69 ms`, batch `4.823 ms` |
| Held-out full Phase 3 | Accuracy@1 `96,08%`, Recall@5 `98,69%`, MRR@5 `97,22%`, NDCG@5 `97,60%`, exact regression `0`, p95 `71 ms`, batch `5.186 ms`; `qualityGatePassed=true` |
| Rollout decision | Phase 3 **Complete local + staged-ready**; feature vẫn mặc định tắt và response vẫn `legacy`/`SUGGESTED` tới khi Phase 2 staged full reindex/read alias hoàn tất |

## 12. Checkpoint code hiện tại — 2026-10-14

- [x] Dev default `HYBRID`, TEI embedding, attributes/reranker/indexer/normalizer bật; production config chưa bật search tường minh.
- [x] Fallback toàn request khi hybrid lỗi và fallback riêng query khi hybrid trả rỗng; embedding lỗi có lexical-only, không auto-switch ONNX.
- [x] `MatchRequest.experiment_key`, response exposure/required và feedback event ID/rating là các protobuf field additive.
- [x] Company allowlist/kill switch, SHA-256 salted sticky assignment; control legacy và treatment hybrid độc lập global mode.
- [x] Readiness fail trước exposure thì không gán experiment; sau assignment, hybrid lỗi/empty query có `TREATMENT_FALLBACK`.
- [x] Exposure/feedback JSONL, HMAC privacy, retention/size cap và metric labels giới hạn cardinality.
- [x] Script report intent-to-treat, invoice-clustered bootstrap, sample-size/uplift/Top-5/exact/fallback/latency gate.
- [x] Có tests cho assignment, privacy, feedback và routing experiment; Surefire XML ngày 13/10 ghi tổng `90` tests, `0` failure/error, `3` skipped, không phải suite chạy lại ngày 14/10.
- [ ] Xác nhận caller giữ experiment key/exposure/candidate IDs, UI bắt rating và gửi feedback sau commit trên đúng branch/môi trường.
- [ ] Kiểm chứng restart/multi-instance: exposure context và dedup cache chỉ ở memory; giữ exposure logs để report join feedback mất context.
- [ ] Thu dữ liệu A/B thực tế và đạt decision gate trước khi đề xuất rollout; Phase 4/5 vẫn chưa bắt đầu.
