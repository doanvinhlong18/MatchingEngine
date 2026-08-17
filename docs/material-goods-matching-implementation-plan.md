# Kế hoạch triển khai — Material Goods Matching Engine

> Tài liệu này là **kế hoạch thực thi** (execution plan), trả lời câu hỏi "làm gì, theo thứ tự nào, khi nào xong". Toàn bộ quyết định kiến trúc/kỹ thuật (vì sao chọn cái này chứ không phải cái kia) nằm ở `material-goods-matching-plan.md` — tài liệu này chỉ tham chiếu tới các mục số (vd: mục 0.6, mục 38) chứ không lặp lại nội dung.

---

## 0. Nguyên tắc triển khai đã chốt

1. **Làm full Java trước, hạ tầng ML sau.** Phase 0-1 không đụng tới Qdrant/BGE-M3/Cross-Encoder Reranker — thuần Java, chạy được ngay trên hạ tầng hiện có của dbtservice, không cần server/Docker mới.
2. **Docker cho hạ tầng ML/vector, không bắt buộc cho Java service.** Qdrant và Python ML Service (BGE-M3 + Vietnamese_Reranker) chạy Docker khi tới Phase 2. Material Matching Service (Spring Boot) có thể tiếp tục deploy giống dbtservice hiện tại (không Docker) nếu team chưa cần đổi thói quen vận hành.
3. **Không chặn tiến độ Phase 0-1 để chờ quyết định hạ tầng ML** — quyết định model (BGE-M3, Vietnamese_Reranker) đã chốt, nhưng việc dựng Docker/Python service chỉ cần sẵn sàng **trước khi bắt đầu Phase 2**, không cần làm ngay.
4. Mỗi phase có **điều kiện hoàn thành (exit criteria)** rõ ràng — không chuyển phase tiếp theo khi chưa đạt, kể cả khi có áp lực thời gian (đặc biệt Phase 6 — không làm Learning-to-Rank khi chưa đủ dữ liệu feedback thật).

---

## 1. Tổng quan lộ trình

| Phase | Nội dung chính | Cần hạ tầng mới? | Có việc phải làm ở repo khác (`ebweb200`/FE)? |
|---|---|---|---|
| 0 | Data instrumentation + khung service mới | Không | **Có — Luồng 1 "Tạo chứng từ": proxy BE + fix filter FE (mục 0.6 điểm 6-7)** |
| 1 | Lexical matching (full Java) | Không | Không |
| 2 | Semantic retrieval (Qdrant + BGE-M3) | **Có — Docker** | **Có — Outbox insert tại `MaterialGoodsServiceImpl`** |
| 3 | Mapping Memory (SQL Server trực tiếp, không cache) | Không | Không |
| 4 | Hybrid Ranking + Cross-Encoder Reranker | Có — thêm model vào Python service | Không |
| 5 | Attribute Extraction nâng cao | Không | Không |
| 6 | Learning to Rank | Không (dùng lại hạ tầng) | Không |

---

## 2. Phase 0 — Data instrumentation + khung service mới

**Mục tiêu**: bắt đầu thu dữ liệu ngay, dựng khung Material Matching Service để mọi phase sau có chỗ để code vào.

**Việc cần làm**:

- [ ] Tạo project mới `Material Matching Service` — Spring Boot 2.5.5/Java 11, package gốc `vn.softdreams.materialmatchingservice` (mục 22.2).
- [ ] Định nghĩa `.proto` cơ bản (`material_matching.proto`, mục 23) — service `Match`/`SubmitFeedback`, message rỗng ban đầu (server chỉ trả `UNMATCHED` cho mọi request).
- [ ] Thêm `MaterialGoodsMatchingGrpcClient` trong dbtservice (mirror `PPBillTaxGrpcClientImpl`, mục 22.1).
- [ ] Sửa `SyncInvoiceServiceImpl.findAllMaterialGoodsMap` — bỏ exact-match SQL, forward toàn bộ description sang Material Matching Service qua gRPC (mục 0.6/23). Đây là điểm gọi cho **Luồng 2** ("Kết quả xử lý hóa đơn", mục 0.3). Rủi ro vì đụng vào hàm production đang chạy — cần review kỹ, có thể feature-flag để bật/tắt nhanh nếu có vấn đề.
- [ ] **MỚI (mục 0.2b/0.3/0.6 điểm 6-7, phát hiện sau khi đọc lại code FE/BE) — Luồng 1 ("Tạo chứng từ", SA trước, quan trọng hơn Luồng 2 về nghiệp vụ)**:
  - [ ] Thêm endpoint mới trong dbtservice `POST /api/account-tax-new/find-material-goods-by-names` (mục 24) — nhận `List<String> descriptions`, gọi cùng gRPC client ở trên, trả `List<MaterialGoodsDTO>` (tái dùng DTO từ `core-model.jar`) theo đúng thứ tự với input.
  - [ ] **Sửa BE `200133ebwebbe`** — `MaterialGoodsResource.findAllByCompanyID()` (`/api/material-goods/find-all-by-list-name`, chỉ biến thể SA) đổi từ query cục bộ (`materialGoodsService.findMaterialGoodsByMaterialGoodsName`) sang proxy RestTemplate gọi endpoint mới ở trên — pattern giống `TaxSyncService`. **Đây là thay đổi ở repo ngoài dbtservice, cần cẩn trọng hơn mức bình thường vì ảnh hưởng trực tiếp màn hình tạo chứng từ đang chạy production.**
  - [ ] **Sửa FE `200133ebwebfe`** — `list-invoice.component.ts` (3 chỗ dùng chung pattern, phần `sABillTaxDetails`) — bỏ đoạn tự lọc `localeCompare(description, materialGoodsName)`, lấy kết quả theo index tương ứng với `listMaterialGoodsName` đã gửi. **Bắt buộc phải làm cùng lúc với 2 việc trên** — nếu thiếu, kết quả match không-exact từ Material Matching Service sẽ bị FE tự loại bỏ, coi như vô tác dụng.
  - [ ] Biến thể mua hàng (`-ppservice`/PP) **chưa làm ở Phase 0** — giữ nguyên hành vi cũ, làm ở đợt sau khi Luồng 1 bên bán đã ổn định.
- [ ] Tạo bảng `MaterialGoodsMappingHistory` (mục 8.2) — qua đúng quy trình migration thủ công của BE (`dbchangelog/table/`, DBA quản lý — mục 8, lưu ý vị trí vật lý).
- [ ] Feedback API tại dbtservice (`POST /api/account-tax-new/material-goods-mapping-feedback`, mục 24) — forward qua gRPC `SubmitFeedback`, ghi vào `MaterialGoodsMappingHistory`.
- [ ] Log toàn bộ item (kể cả case trạng thái `UNMATCHED` do service còn rỗng) — đây chính là dữ liệu Phase 1+ cần dùng.

**Điều kiện hoàn thành**: request `find-material-goods-map` (Luồng 2) VÀ `find-material-goods-by-names` (Luồng 1, SA) chạy end-to-end qua gRPC (dù luôn trả `UNMATCHED`), không có regression so với hành vi cũ ở phần BE/FE cho cả 2 luồng, feedback ghi được vào DB.

**Lưu ý quan trọng — khác biệt tạm thời so với kiến trúc đích (mục 0.7)**: ở Phase 0, chưa có Qdrant nên Material Matching Service **chưa thể tuân thủ tuyệt đối "không query SQL Server lúc match"** — đây là trạng thái trung gian chấp nhận được, chỉ áp dụng cho tới khi Phase 2 hoàn thành. Không cần cố gắng đạt kiến trúc cuối cùng ngay từ Phase 0.

---

## 3. Phase 1 — Lexical matching (full Java, đang làm)

**Mục tiêu**: giải quyết alias, đảo thứ tự từ, typo đơn giản — hoàn toàn bằng Java, không cần Docker/Qdrant/Python.

**Việc cần làm**:

- [ ] `QueryNormalizer` — chuẩn hoá text (bỏ dấu, uppercase/lowercase, bỏ khoảng trắng thừa — mục 11 bước 1).
- [ ] `AliasExpander` — alias dictionary (mục 8.4/11 bước 2). Bảng `MaterialAlias` cần migration tương tự `MaterialGoodsMappingHistory` (qua DBA).
- [ ] `UnitNormalizer` — chuẩn hoá đơn vị (0.5L -> 500ml, phi 10 -> D10, mục 11 bước 3).
- [ ] `QueryFeatures`/`AttributeExtractor` — tokenize + extract attribute bằng regex/rule (mục 11 bước 4-5).
- [ ] Token-set/Jaccard similarity (mục 12.3), Fuzzy similarity/Levenshtein (mục 12.4) — tính thuần Java, trên **candidate set lấy tạm từ SQL Server** (ngoại lệ tạm thời, xem lưu ý ở Phase 0) vì Qdrant chưa tồn tại.
- [ ] Exact normalized match (mục 12.2) — tạm thời vẫn còn có thể query SQL Server trực tiếp ở giai đoạn này (sẽ chuyển hẳn sang đọc Qdrant payload khi Phase 2 xong).

**Điều kiện hoàn thành**: các case ở mục 4 (Case 4 - đảo thứ tự từ, Case 6 - viết tắt/alias, Case 7 - typo) chạy đúng trên dữ liệu thử nghiệm thực tế, không cần semantic embedding.

---

## 4. Phase 2 — Semantic Retrieval (Qdrant + BGE-M3) — mốc hạ tầng quan trọng nhất

**Mục tiêu**: xử lý được case khác từ nhưng cùng nghĩa (mục 4, Case 2), và chính thức chuyển toàn bộ candidate data sang Qdrant — từ đây trở đi mục 0.7 (không query SQL Server lúc match) mới thực sự áp dụng đầy đủ.

**Hạ tầng cần chuẩn bị trước khi bắt đầu**:

- [ ] Docker Engine trên server chạy Material Matching Service (Windows → cần WSL2 backend, xem thảo luận đã chốt).
- [ ] Qdrant container (mục 6) — cấu hình collection cho MaterialGoods, dense (1024-dim, distance `Cosine` hoặc theo model) + sparse vector.
- [ ] Python ML Service container — FastAPI + `FlagEmbedding`, load `BAAI/bge-m3` (mục 7), expose `POST /embed` (batch).

**Việc cần làm (Java)**:

- [ ] `EmbeddingProvider` interface + `LocalEmbeddingProvider` (gọi HTTP sang Python ML Service, mục 7/22.2).
- [ ] `QdrantClient`/`MaterialGoodsVectorRepository`/`VectorIndexService` (mục 22.2).
- [ ] **Outbox pattern** (mục 25) — bảng `OutboxEvent` (migration DBA), worker trong Material Matching Service đọc PENDING → build search document (mục 10) → gọi BGE-M3 → upsert Qdrant.
- [ ] **Sang repo `ebweb200`, thêm `INSERT OutboxEvent`** trong cùng transaction tại `MaterialGoodsServiceImpl` (nơi CRUD `MaterialGoods` chính, mục 25) — đây là thay đổi duy nhất cần đụng tới BE trong toàn bộ dự án. Tự làm luôn từ đầu Phase 2 (trước khi build Outbox worker phía Material Matching Service), vì nếu để tới cuối phase mới thêm, sẽ không có dữ liệu thật để test worker đọc Outbox.
- [ ] Full reindex job (mục 26) — backfill toàn bộ `MaterialGoods` hiện có vào Qdrant lần đầu (keyset pagination, không dùng OFFSET lớn).
- [ ] Semantic Retriever (mục 12.6) + chuyển Exact/Lexical/Fuzzy (mục 12.2-12.4) từ đọc SQL (Phase 1, tạm thời) sang đọc payload Qdrant — chính thức khớp mục 0.7.
- [ ] Mapping Memory/Alias bắt đầu được dùng thật ở bước tra cứu — Bulk SELECT SQL Server trực tiếp, không qua cache (dù bảng logic đã có từ Phase 0/1) — mục 27.

**Điều kiện hoàn thành**: Qdrant chứa đầy đủ MaterialGoods hiện có (qua reindex) + đồng bộ realtime qua Outbox khi có thay đổi; Material Matching Service không còn query SQL Server nào trong đường match (đúng mục 0.7); Semantic Retriever trả candidate hợp lý cho Case 2 (mục 4).

**Rủi ro lớn nhất của phase này**: quên/trễ thêm `INSERT OutboxEvent` ở `ebweb200` — nếu thiếu, Qdrant sẽ không có dữ liệu mới/cập nhật, cả hệ thống chạy trên dữ liệu cũ dần lệch với SQL Server thật. Nên làm bước này **trước tiên** trong Phase 2, không để cuối cùng.

---

## 5. Phase 3 — Mapping Memory

**Mục tiêu**: học thói quen mapping theo User/Company/Partner (mục 4 Case 1, Case 9, Case 10).

**Việc cần làm**:

- [ ] Bảng `MaterialGoodsMappingMemory` (migration DBA, mục 8.3).
- [ ] `MappingMemoryService` — cập nhật frequency/recency/confidence sau mỗi feedback (mục 31).
- [ ] Historical Retriever (mục 12.1) đọc trực tiếp từ bảng `MaterialGoodsMappingMemory` (Bulk SELECT theo key, gộp batch — mục 27), cập nhật ngay khi feedback ghi (mục 31), không cần job refresh riêng.
- [ ] Cold start fallback theo tầng: User → Company+Partner → Company → Pure Retrieval (mục 10/30).

**Điều kiện hoàn thành**: case lặp lại nhiều lần (mục 4 Case 1) được ưu tiên đúng theo lịch sử, có time decay (mục 16.4) hoạt động đúng khi test với dữ liệu giả lập nhiều mốc thời gian.

---

## 6. Phase 4 — Hybrid Ranking + Cross-Encoder Reranker

**Mục tiêu**: kết hợp toàn bộ tín hiệu (semantic, lexical, attribute, habit, cross-encoder) thành FinalScore, kích hoạt Confidence Model + auto-fill Top-1 (mục 19).

**Hạ tầng cần chuẩn bị**:

- [ ] Thêm model `AITeamVN/Vietnamese_Reranker` vào Python ML Service đã có ở Phase 2 (cùng container/process, mục 7/15.1) — không cần deploy unit mới, chỉ load thêm model, expose `POST /rerank`.

**Việc cần làm**:

- [ ] `AttributeValidator` (mục 14) — HARD/SOFT attribute, chạy TRƯỚC cross-encoder để không lãng phí lượt gọi cho candidate chắc chắn sai.
- [ ] `CrossEncoderReranker` (mục 15.1/22.2) — gọi batch `/rerank` trên shortlist Top 20-50 sau Attribute Validation.
- [ ] `CandidateFeatureService` — ráp đầy đủ feature vector (mục 15), gồm `crossEncoderScore`.
- [ ] `WeightedRankingService` (mục 17) — FinalScore với trọng số baseline đã đề xuất (`crossEncoderScore` 0.25).
- [ ] `ConfidenceService` (mục 19) — luôn auto-fill Top-1 khi có candidate; `UNMATCHED` chỉ khi candidate rỗng. Khi làm tới phần FE hiển thị kết quả, nhớ đúng quyết định UX đã chốt ở mục 19: tín hiệu trực quan phân biệt AUTO_MATCHED/SUGGESTED, KHÔNG làm popup xác nhận chặn luồng.
- [ ] Failure handling (mục 36) — timeout ngắn + circuit breaker cho cả BGE-M3 và Cross-Encoder Reranker Service; phân biệt rõ 2 loại outage (BGE-M3/Qdrant down → toàn bộ UNMATCHED, Cross-Encoder down → chỉ giảm chất lượng rerank, không chặn).

**Điều kiện hoàn thành**: Case 3 (mục 4, semantic + habit xung đột) và Case 5 (attribute mismatch nghiêm trọng) xử lý đúng; Precision@1 đo được trên tập test nội bộ đạt ngưỡng chấp nhận được (mục 28) trước khi bật auto-fill cho traffic thật.

---

## 7. Phase 5 — Attribute Extraction nâng cao

**Mục tiêu**: giảm false positive giữa các mặt hàng gần giống (mục 4 Case 5) bằng rule/regex/parser chuyên biệt hơn cho size, weight, volume, diameter, model, brand, spec.

**Việc cần làm**: mở rộng `AttributeExtractor` (mục 22.2) — không cần hạ tầng mới, thuần Java, dựa trên dữ liệu attribute mismatch thực tế thu thập được từ Phase 0-4 (log candidate/feature scores, mục 29).

---

## 8. Phase 6 — Learning to Rank (chỉ làm khi đủ dữ liệu)

**Điều kiện tiên quyết — KHÔNG bắt đầu phase này cho tới khi**: `MaterialGoodsMappingHistory` đã tích luỹ đủ feedback thật (số lượng cụ thể cần team tự đánh giá dựa trên volume hóa đơn thực tế, không có con số cứng).

**Việc cần làm**:

- [ ] Train ranking model (LightGBM/XGBoost/LambdaMART, mục 18) trên feature vector đã log (mục 15).
- [ ] Cân nhắc thêm: fine-tune trực tiếp bi-encoder (BGE-M3) và cross-encoder (Vietnamese_Reranker) trên cặp (query, MaterialGoods được chọn) từ `MaterialGoodsMappingHistory` — tận dụng đúng dữ liệu domain VTHH thật, thay vì chỉ dựa vào pretrain chung chung.
- [ ] Validate offline (Recall@K, MRR, NDCG — mục 28) trước khi A/B test với traffic thật.

**Điều kiện hoàn thành**: model mới cải thiện Precision@1/MRR so với Weighted Reranking (Phase 4) trên tập validation, đã qua A/B test không suy giảm so với baseline.

---

## 9. Hạ tầng cần chuẩn bị — tổng hợp theo mốc

| Thời điểm | Cần chuẩn bị | Ghi chú |
|---|---|---|
| Ngay bây giờ (Phase 0-1) | Không có gì mới | Dùng lại Java/Maven/SQL Server datasource hiện có của dbtservice |
| Trước khi bắt đầu Phase 2 | Docker Engine (+ WSL2 nếu server Windows), Qdrant container, Python 3.x + FlagEmbedding, datasource SQL Server riêng cho Material Matching Service | Nên chuẩn bị song song lúc đang làm Phase 1, không để tới sát ngày mới cài |
| Trước khi bắt đầu Phase 4 | Thêm model Vietnamese_Reranker vào Python ML Service đã có | Không cần hạ tầng mới, chỉ load thêm model |

---

## 10. Việc cần làm ở các phần khác của hệ thống (tự làm, không phụ thuộc team ngoài)

> Toàn bộ dự án tự triển khai một mình (BE, DBA/migration, FE đều tự làm) — không có rủi ro chờ team khác phản hồi. Mục này chỉ còn là **checklist thứ tự làm** để không quên phần nào nằm ngoài repo `dbtservice`/Material Matching Service.

- **Sửa `ebweb200` (BE) — Luồng 1, Phase 0**: `MaterialGoodsResource.findAllByCompanyID()` (`/material-goods/find-all-by-list-name`, SA) đổi thành proxy sang dbtservice thay vì query cục bộ (mục 0.6 điểm 6, mục 2 Phase 0). Làm cùng đợt với endpoint mới ở dbtservice và fix FE bên dưới — 3 việc này phải đi cùng nhau, thiếu 1 là hỏng cả luồng.
- **Sửa `ebweb200` (BE) — Outbox, Phase 2**: thêm `INSERT OutboxEvent` tại `MaterialGoodsServiceImpl` (mục 25). Làm việc này **đầu tiên trong Phase 2**, trước khi viết Outbox worker phía Material Matching Service — có vậy mới có dữ liệu Outbox thật để test worker.
- **Migration DB**: 4 bảng mới (`MaterialGoodsMappingHistory`, `MaterialGoodsMappingMemory`, `MaterialAlias`, `OutboxEvent`) đi qua đúng quy trình `dbchangelog/table/` thủ công hiện có (mục 8) — dù tự làm một mình vẫn nên theo đúng quy trình này để không lệch với cách BE đang quản lý schema production. Thứ tự hợp lý: `MaterialGoodsMappingHistory`/`MaterialAlias` ngay ở Phase 0/1; `OutboxEvent`/`MaterialGoodsMappingMemory` trước khi bắt đầu code Phase 2.
- **Sửa `200133ebwebfe` (FE) — Luồng 1, Phase 0**: `list-invoice.component.ts` — bỏ filter `localeCompare` theo tên, lấy kết quả theo index (mục 0.6 điểm 7, mục 2 Phase 0). Bắt buộc, không phải tối ưu tuỳ chọn.
- **Sửa FE — UX auto-fill, Phase 4**: áp dụng đúng quyết định UX ở mục 19 — tín hiệu trực quan phân biệt AUTO_MATCHED/SUGGESTED, không làm popup xác nhận chặn luồng.

---

## 11. Theo dõi tiến độ & định nghĩa "xong"

Dùng đúng bộ metrics đã định nghĩa ở mục 28 của kiến trúc:

- Precision@1 (tổng thể + theo tier AUTO_MATCHED/SUGGESTED)
- Override rate theo tier
- Unmatched rate
- Recall@1/3/5/10, MRR, NDCG@K (giai đoạn có Semantic Retrieval trở đi)

Không nên tuyên bố một phase "xong" chỉ vì code chạy được — phải đo được ít nhất Precision@1 trên tập test trước khi chuyển phase tiếp theo, đặc biệt từ Phase 4 trở đi (vì auto-fill unconditional đặt cược nhiều vào chất lượng ranking).
