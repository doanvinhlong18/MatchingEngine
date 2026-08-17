# Personalized Hybrid Information Retrieval for Material Goods Mapping

## 0. Hiện trạng thực tế đã xác minh (BE `ebweb200` & `dbtservice`) — quyết định kiến trúc

> Mục này ghi lại kết quả khảo sát thực tế 2 codebase trước khi triển khai, và quyết định kiến trúc đã chốt. Các mục 1-45 phía dưới đã được cập nhật theo quyết định này; nên đọc mục này trước.

### 0.1. `dbtservice` là gì (đính chính)

`dbtservice` (repo `D:\Work\dbtservice`, package gốc `vn.softdreams.dbtservice`) **không phải** service "Danh mục dùng chung" như tên datasource `DBT` trong CLAUDE.md của BE gợi ý. Toàn bộ codebase của nó xoay quanh **đồng bộ hóa đơn điện tử với Tổng cục Thuế (GDT)** — "DBT" ở đây nhiều khả năng là viết tắt của **"Đồng Bộ Thuế"**, không phải "Danh mục dùng chung". Package lõi là `vn.softdreams.dbtservice.service.dongbothue` (autoSync, eta, integration, priority, rateManager, taskRepository, rabbitmqdelay, rabbitmqtask...).

Stack: Java 11, Spring Boot 2.5.5, JHipster 7.3.1, Maven, đóng gói war, `skipClient: true` (không có FE riêng). Dùng chung 3 jar nội bộ với BE: `libs/core-config.jar`, `libs/core-model.jar` (chứa entity `MaterialGoods`, `Unit`, `MaterialGoodsCategory`...), `libs/core-voucher.jar`.

### 0.2. Matching đã tồn tại — ở mức thô sơ, và có tới **2 cài đặt độc lập** cho 2 màn hình khác nhau

> **Đính chính quan trọng** (đã xác minh lại bằng cách đọc trực tiếp code FE `200133ebwebfe` + BE `200133ebwebbe`, ngoài phạm vi ban đầu chỉ xem dbtservice): mục này ban đầu chỉ mô tả MỘT cài đặt exact-match (trong dbtservice). Thực tế có **2 cài đặt exact-match độc lập, phục vụ 2 màn hình khác nhau, KHÔNG dùng chung code**:

**(a) dbtservice — phục vụ màn "Kết quả xử lý hóa đơn"**: `SyncInvoiceServiceImpl.findAllMaterialGoodsMap()` (`D:\Work\dbtservice\src\main\java\vn\softdreams\dbtservice\service\impl\SyncInvoiceServiceImpl.java`, ~dòng 351), expose qua `POST /api/account-tax-new/find-material-goods-map`, nhận **danh sách invoiceID** (tự load description bên trong). FE gọi qua `ResultInvoiceService.getMaterialGoodsMap()` (`result-invoice.component.ts`).

**(b) BE `ebweb` — phục vụ màn "Danh sách hóa đơn" (nút "Tạo chứng từ")**: `MaterialGoodsResource.findAllByCompanyID()` (`200133ebwebbe/.../web/rest/MaterialGoodsResource.java:875`), expose qua `POST /api/material-goods/find-all-by-list-name` (bán hàng) và `.../find-all-by-list-name-ppservice` (mua hàng), nhận **danh sách tên VTHH dạng string** — xử lý hoàn toàn cục bộ trong BE qua `materialGoodsService.findMaterialGoodsByMaterialGoodsName(...)`, **không đụng dbtservice**. FE gọi qua `MaterialGoodsService.getAllMaterialGoodsByListName()` (`material-goods.service.ts`), rồi **FE tự lọc lại kết quả bằng so khớp tên tuyệt đối** (`localeCompare`, xem mục 0.3) — chi tiết này ảnh hưởng trực tiếp tới thiết kế response ở mục 0.6 điểm 6-7.

Thuật toán của cả 2 cài đặt giống nhau về bản chất: chuẩn hoá text rồi **so khớp chính xác tuyệt đối** — không có fuzzy/semantic gì cả, khác một ký tự/thứ tự từ/viết tắt/đơn vị khác cách viết đều fail. Khác nhau ở input contract: (a) nhận ID, xử lý server-side hoàn toàn trong dbtservice; (b) nhận tên, xử lý cục bộ trong BE **và còn lọc thêm lần nữa ở phía FE**.

> **Cập nhật quan trọng (mới nhất, xem mục 0.6)**: cả 2 cài đặt exact-match trên **không còn được dùng làm bước match chính nữa** — thay bằng Material Matching Service cho cả 2. Khác với giả định ban đầu (chỉ biết tới (a)), **màn hình (b) "Tạo chứng từ" mới là màn hình quan trọng nhất về mặt nghiệp vụ** — vì đây là nơi kết quả match thực sự được dùng để tạo chứng từ kế toán, không chỉ để hiển thị review như (a). mục 0.6 điểm 6-7 mô tả quyết định route lại (b) sang Material Matching Service, kèm thay đổi cần thiết ở cả BE lẫn FE.

### 0.3. Luồng dữ liệu thực tế FE ↔ BE ↔ dbtservice — **có 3 luồng độc lập, không phải 1**

> **Đính chính**: bản trước hiểu nhầm `priority/submit` là nơi trigger `findAllMaterialGoodsMap` — **sai**, đây là 2 luồng hoàn toàn độc lập. Đã xác minh lại bằng code, có tổng cộng 3 luồng liên quan (hoặc dễ nhầm là liên quan) tới VTHH. Cả 3 đều **không gọi thẳng dbtservice từ FE** — luôn qua BE trước — nhưng theo 3 đường khác nhau:

**Luồng 1 — "Tạo chứng từ" (màn Danh sách hóa đơn — quan trọng nhất cho bài toán này, mục 0.2b):**

```text
FE (list-invoice.component.ts, nút "Tạo chứng từ")
 |  POST /api/material-goods/find-all-by-list-name[-ppservice]
 v
BE (ebweb) — MaterialGoodsResource.findAllByCompanyID()
 |  materialGoodsService.findMaterialGoodsByMaterialGoodsName(listTen, null)  -- xử lý cục bộ, KHÔNG gọi dbtservice
 v
Trả List<MaterialGoodsDTO> (pool ứng viên theo tên) về FE
 |
 v
FE tự lọc lại bằng localeCompare(description, materialGoodsName) -- exact-match LẦN 2, phía client
```

**Luồng 2 — "Kết quả xử lý hóa đơn" (màn review sau khi đồng bộ, mục 0.2a):**

```text
FE (result-invoice.component.ts)
 |  POST /api/account-tax-new/find-material-goods-map  (nhận invoiceIDs)
 v
BE — route theo prefix /api/account-tax-new/**
 v
dbtservice — SyncInvoiceServiceImpl.findAllMaterialGoodsMap
 |  JSON response
 v
BE trả nguyên JSON về FE, không xử lý/transform thêm
```

**Luồng 3 — `/api/priority/submit` (KHÔNG liên quan VTHH — nêu ở đây chỉ để đính chính hiểu nhầm trước đó):**

```text
FE
 |  POST /api/priority/submit
 v
BE (ebweb200) — PriorityController.java:61-73
 |  taxService.syncInvoice(rawRequest)
 v
TaxSyncService (BE, RestTemplate + header api-internalkey)
 |  POST tới Constants.TaxService.API_TAXSERVICE (hằng số trong core-model.jar)
 v
dbtservice — xử lý việc nộp/đồng bộ ưu tiên, đi xa hơn tới hệ thống GDT thật
 |  JSON response
 v
BE trả nguyên JSON về FE, không xử lý/transform thêm
```

BE đóng vai trò **proxy chuyển tiếp thuần** ở Luồng 2 và 3 (raw passthrough qua `Map<String,Object>`), không parse/transform payload theo nghiệp vụ cụ thể — **không cần sửa gì ở BE** cho 2 luồng này. Luồng 1 thì khác — xử lý hoàn toàn cục bộ trong BE (không proxy), nên cần một thay đổi thực sự ở BE để route sang Material Matching Service (mục 0.6 điểm 6-7).

**Quyết định**: Material Matching Service phục vụ **cả Luồng 1 (mục tiêu chính, mục 0.6 điểm 6-7) lẫn Luồng 2 (như plan gốc đã thiết kế, mục 23/24)** — dùng chung 1 backend nhưng qua 2 lối vào REST khác nhau ở phía dbtservice vì input contract khác nhau (tên vs ID).

### 0.4. Vị trí vật lý của MaterialGoods

`MaterialGoods` không phải source code của BE hay dbtservice — nó là entity dùng chung nằm trong `core-model.jar` (`core.eb.model.domain.MaterialGoods`), cả 2 service cùng import qua dependency system-scope. Dữ liệu vật lý nằm trong SQL Server theo từng company/nhóm (`EASYBOOKS134`, `EASYBOOKS`...) — dbtservice kết nối vào **cùng DB này**, chỉ khác pool/datasource riêng (`DbtRoutingDataSource`, route theo app `"133"`/`"200"`). Không tồn tại một DB "danh mục dùng chung" tách biệt nào ở tầng SQL Server cho MaterialGoods — cả CLAUDE.md của BE (mô tả datasource `DBT`) lẫn `DatabaseDBTConfiguration.java` được nhắc tới đều không còn tồn tại/live trong source hiện tại của BE.

Bảng `MaterialGoods` (DDL thật tại `dbchangelog_real:6884` trong repo BE) **đã có sẵn SQL Server full-text index** trên `(MaterialGoodsCode, MaterialGoodsName)` (`dbchangelog_real:6942`) nhưng **chưa được code nào sử dụng** — toàn bộ query hiện tại (cả BE lẫn dbtservice) dùng `LIKE '%...%'` hoặc exact-match sau normalize. Đây là hạ tầng lexical rẻ tiền nên tận dụng trước khi build semantic search bằng Qdrant.

### 0.5. Hạ tầng KHÔNG tồn tại (green-field, xác nhận qua grep toàn bộ 2 repo)

- Không có Qdrant, Elasticsearch/OpenSearch, pgvector, embedding, cosine similarity, Levenshtein, trigram, thư viện fuzzy-matching nào — ở cả BE lẫn dbtservice.
- Không có Outbox pattern nào (không bảng, không khái niệm publish-flag/relay...) — ở cả 2 repo. `EbChangeVoucher` trong dbtservice gần giống nhưng là bảng "pending change" cho recompute sổ sách, không phải outbox tổng quát.
- Java thực tế của **cả 2 service** là **11** (Spring Boot 2.5.5), không phải 17+ như bản kế hoạch gốc giả định.

### 0.6. Quyết định kiến trúc đã chốt

1. **Cập nhật mới nhất — bỏ hẳn bước exact-match SQL cục bộ**: `findAllMaterialGoodsMap` **không còn tự chạy exact-match bằng SQL Server nữa**. Signature/endpoint (`POST /api/account-tax-new/find-material-goods-map`, mục 0.2) giữ nguyên để BE/FE không phải đổi gì, nhưng toàn bộ thân hàm giờ chỉ làm một việc: lấy danh sách mô tả VTHH của **mọi item trong request** và forward sang Material Matching Service. Lý do đổi: exact-match giờ đã là một retrieval signal bên trong Material Matching Service (Exact Retriever, mục 12.2 — chạy trên payload Qdrant, không phải SQL); duy trì song song 2 cơ chế exact-match khác nhau (một ở SQL, một ở Qdrant) là dư thừa — gộp làm một, bớt một tầng round-trip SQL không cần thiết.
2. Không còn khái niệm "rẽ nhánh khi rỗng". **Mọi item, không phân biệt**, đều đi thẳng qua Material Matching Service để chạy Hybrid Retrieval + Personalized Ranking — kể cả các case mà trước đây exact-match SQL từng xử lý được ngay (những case này vẫn được xử lý, chỉ khác là qua Exact Retriever của Material Matching Service thay vì qua SQL, và vẫn kỳ vọng ra `AUTO_MATCHED` với confidence cao — mục 3.3, mục 19).
3. Module mới là **module độc lập, tạo mới hoàn toàn** (không nhét logic vào trong `SyncInvoiceServiceImpl`), được triển khai ngay từ đầu như **một service riêng biệt, tách khỏi dbtservice** (gọi là **Material Matching Service**), không đợi đến khi có nhu cầu mở rộng mới tách như mục 41 (bản gốc) đề xuất. Lý do: tách sẵn từ đầu tránh phải viết lại interface/đóng gói lại thành service khi nhu cầu tách xuất hiện sau này (embedding/vector workload tăng, cần scale riêng, cần release cycle khác nhịp đồng bộ thuế — các lý do liệt kê ở mục 41 gốc), và dbtservice hiện tại vẫn còn nguyên nhiệm vụ chính là đồng bộ hóa đơn GDT, không nên gánh thêm một domain khác biệt (matching/ranking/vector search) trong cùng JVM/deploy unit.
4. **`dbtservice` vẫn là nơi orchestrate** luồng match chính, nhưng vai trò của nó giờ chỉ còn là **forward toàn bộ item** (không lọc, không xử lý trước) sang **Material Matching Service** qua **gRPC** — tái dùng đúng pattern gRPC + `.proto` mà dbtservice đã có tiền lệ (`PPBillTax`/`SABillTax`, `@GrpcClient`, xem mục 41 gốc). Không còn logic exact-match cục bộ nào trong dbtservice để "giữ nguyên" — mục 0.2 giờ chỉ còn giá trị mô tả lịch sử của cách làm cũ.
5. BE (`ebweb200`) **không cần thay đổi cho Luồng 2** ("Kết quả xử lý hóa đơn", mục 0.3) — tiếp tục forward nguyên trạng như hiện tại. API feedback riêng (khi user xác nhận mapping thủ công trên FE) vẫn đặt endpoint tại dbtservice (để giữ nguyên cơ chế proxy hiện có của BE/FE), nhưng dbtservice forward request đó sang Material Matching Service qua gRPC thay vì xử lý in-process. **Điểm này KHÔNG áp dụng cho Luồng 1 — xem điểm 6-7 mới bên dưới.**
6. **MỚI — Luồng 1 ("Tạo chứng từ") route lại sang Material Matching Service, phạm vi đợt 1 chỉ SA (bán hàng)**: `MaterialGoodsResource.findAllByCompanyID()` (`POST /api/material-goods/find-all-by-list-name`, phía BE) đổi từ xử lý cục bộ (`materialGoodsService.findMaterialGoodsByMaterialGoodsName`) sang **proxy sang dbtservice** — đúng pattern RestTemplate mà `TaxSyncService` đã dùng cho Luồng 3 (`priority/submit`, mục 0.3), KHÔNG dùng gRPC trực tiếp từ BE (gRPC chỉ dùng cho chặng dbtservice → Material Matching Service, mục 22/23). Đây là **thay đổi thực sự cần ở BE**, đính chính lại điểm 5 phía trên (viết khi chưa phát hiện ra Luồng 1). Biến thể mua hàng (`-ppservice`) **chưa làm ở đợt 1**, để sau khi Luồng 1 bên bán ổn định.

   dbtservice cần thêm **1 REST endpoint mới** (`POST /api/account-tax-new/find-material-goods-by-names`, mục 24) nhận `List<String> descriptions` (đúng input contract hiện tại của Luồng 1, không phải invoiceID như Luồng 2) — gọi gRPC `match` sang Material Matching Service (mục 23), rồi trả về `List<MaterialGoodsDTO>` (tái dùng nguyên `core.eb.model.dto.MaterialGoodsDTO` từ `core-model.jar` — cùng shape BE đang trả, không cần DTO mới) **theo đúng thứ tự/số lượng với `descriptions` đầu vào** (phần tử `null` cho case `UNMATCHED`) — để bước sau (điểm 7) lấy kết quả theo index thay vì phải so tên. DTO trả về cần đủ field FE `list-invoice.component.ts` đang dùng để tạo chứng từ (`id`, `materialGoodsCode`, `unitID`, `unitName`, `repositoryID`, `reponsitoryAccount`, `revenueAccount`, `expenseAccount`, `mainUnit`, `convertRate`...) — đây chính là lý do thực tế củng cố quyết định Bulk SELECT full attribute cho shortlist ở mục 0.7/35, không chỉ để phục vụ Attribute Validation nội bộ mà còn để trả đủ dữ liệu cho response này.

   > **Đã cân nhắc và loại bỏ**: cho BE gọi thẳng Material Matching Service (gRPC hoặc REST), bỏ qua dbtservice, vì endpoint mới ở dbtservice về bản chất chỉ relay (không tự xử lý gì). Quyết định vẫn giữ dbtservice trong chuỗi gọi vì: (i) dbtservice đã có sẵn tiền lệ gRPC client (`PPBillTax`/`SABillTax`, mục 41) — thêm 1 lần gọi gRPC nữa vào đó rẻ hơn hẳn so với việc bắt BE (2198 file Java, **0 test** theo CLAUDE.md của BE) phải học gRPC lần đầu tiên; (ii) giữ dbtservice làm **cổng vào duy nhất** giúp Material Matching Service chỉ cần lo 1 nguồn gọi thay vì 2 (BE lẫn dbtservice), và cả Luồng 1 lẫn Luồng 2 dùng chung 1 chỗ convert response sang `MaterialGoodsDTO`, đỡ trùng code. Đổi lại tốn thêm 1 hop nội bộ (BE→dbtservice, cùng mạng) — không đáng kể so với latency matching thật (embedding/Qdrant/cross-encoder). Xem sequence diagram chi tiết ở mục 1.1 của `material-goods-matching-system-diagram.md`.
7. **MỚI — cần sửa FE cho Luồng 1 (SA)**: `list-invoice.component.ts` hiện tự lọc lại kết quả bằng `localeCompare(item.description, materialGoodsName)` (mục 0.3 Luồng 1, có 3 chỗ lặp lại cùng logic trong file). Nếu giữ nguyên, kết quả match không-exact từ Material Matching Service sẽ bị chính FE loại bỏ, vô hiệu hoá toàn bộ lợi ích của dự án ở đúng màn hình quan trọng nhất. Phải sửa: bỏ đoạn filter theo tên, lấy kết quả trực tiếp theo index tương ứng với `listMaterialGoodsName` đã gửi (điểm 6). Đây là thay đổi FE thực sự cần, ngoài phạm vi "chỉ sửa BE/dbtservice" ban đầu — biến thể mua hàng (PP) giữ nguyên hành vi cũ cho tới khi làm đợt 2.

### 0.7. Quyết định bổ sung: match-time không quét toàn bộ catalog qua SQL Server — **cập nhật lần 2: bỏ Redis, dùng thẳng SQL Server có index cho tra cứu theo key**

> **Làm rõ phạm vi (quan trọng, đã cập nhật)**: ràng buộc thật sự không phải "không được đụng SQL Server lúc match", mà là **không được quét/tìm kiếm trên toàn bộ catalog MaterialGoods** (hàng chục nghìn dòng, Exact/Lexical/Fuzzy/Semantic Retriever — mục 12.2-12.6) **bằng SQL** — việc đó là của Qdrant, vì 1 query SQL/item ở quy mô này sẽ vi phạm nguyên tắc tránh N+1 (mục 42-8). Còn lại là 2 loại truy vấn khác hẳn về bản chất, dùng SQL Server trực tiếp được — **không cần Redis hay bất kỳ cache nào** — miễn luôn gộp theo batch cho cả request, không lặp N+1:
>
> 1. **Tra cứu theo key** (Historical/Mapping Memory mục 12.1, Alias dictionary mục 8.4/11) — lookup đúng 1 dòng/vài dòng theo khóa đã biết trước (CompanyID+PartnerTaxCode+QueryFingerprint, hoặc Alias text), có index hỗ trợ (mục 27) — hoàn toàn khác quét catalog, chi phí tương đương Bulk SELECT `WHERE ... IN (...)`.
> 2. **Bulk-resolve theo ID sau khi đã có shortlist nhỏ** (Top 20-50 candidate/item, sau Candidate Union mục 13) — lấy đầy đủ attribute/chi tiết phục vụ Attribute Validation (mục 14) và trả kết quả về FE.
>
> Bỏ Redis khỏi kiến trúc (mục 27) vì lý do trên: tra cứu theo key đã đủ rẻ khi có index đúng, không cần thêm một tầng cache/hạ tầng riêng chỉ để tiết kiệm một round-trip vốn đã rẻ.

Tóm tắt ranh giới:

```text
Retrieval toàn catalog (Exact/Lexical/Fuzzy/Semantic, mục 12.2-12.6)  -> KHÔNG query SQL, chỉ Qdrant
Historical/Mapping Memory + Alias (mục 12.1/8.4)                      -> Bulk SELECT SQL Server theo
                                                                          key, gộp batch (KHÔNG Redis)
Candidate Union (mục 13)                                               -> thu hẹp còn Top 20-50/item
Bulk SELECT SQL Server ID IN (...) (gộp batch)                         -> ĐƯỢC PHÉP — lấy đầy đủ
                                                                          attribute cho shortlist
Attribute Validation (mục 14) -> Cross-Encoder (mục 15.1) -> ... -> trả kết quả
```

- **Lexical/exact/fuzzy retrieval** (mục 12.2-12.5): chạy trên dữ liệu đã index trong Qdrant (dùng sparse vector/keyword field của Qdrant cho BM25-like scoring, hoặc so khớp trực tiếp trên field text trong payload), **không** dùng `LIKE`/full-text index SQL Server trực tiếp trong bước retrieval ban đầu. Đây cũng là nơi duy nhất còn lại xử lý "exact match" — thay thế hoàn toàn cho exact-match SQL cũ của `findAllMaterialGoodsMap` (mục 0.6).
- **Mapping Memory / habit score** (mục 12.1, 16, 31): đọc **trực tiếp** từ bảng `MaterialGoodsMappingMemory` — Bulk SELECT theo key, gộp cho cả batch (mục 27), không qua cache trung gian nào. Ghi/update diễn ra ngay khi feedback được ghi (mục 31), nên dữ liệu đọc lần sau luôn mới nhất — không còn khái niệm "cache chưa refresh kịp".
- **Alias dictionary** (mục 8.4): tương tự — Bulk SELECT bảng `MaterialAlias` theo danh sách token cần tra của cả batch, không qua cache.
- **Attribute/chi tiết cho shortlist** (mục 9/14/35, MỚI): được phép Bulk SELECT SQL Server sau khi đã có shortlist Top 20-50/item — vì ở quy mô này chi phí round-trip chấp nhận được, và giảm hẳn yêu cầu Qdrant payload phải đồng bộ đầy đủ mọi field nghiệp vụ (đỡ rủi ro payload lệch dữ liệu thật khi Outbox chưa kịp cập nhật field nào đó).
- SQL Server vẫn là **source of truth** (mục 42, nguyên tắc 1) và vẫn được **ghi** trực tiếp khi user feedback (mục 24, 31) — ràng buộc thật sự chỉ cấm **quét toàn bộ catalog**, không cấm SQL nói chung.
- Hệ quả chấp nhận (chỉ còn áp dụng cho bước retrieval toàn catalog qua Qdrant): nếu Qdrant chưa kịp đồng bộ (MaterialGoods mới tạo, chưa qua Outbox) thì item đó tạm thời không xuất hiện làm candidate ở Exact/Lexical/Fuzzy/Semantic Retriever — chấp nhận độ trễ đồng bộ (eventual consistency) ở bước này. Xem thêm rủi ro outage ở mục 36 (đã cập nhật thêm case SQL Server down ảnh hưởng cả Historical/Alias lẫn bulk-resolve, vì không còn Redis làm lớp đệm).

---

## 1. Mục tiêu bài toán

Hệ thống nhận dữ liệu hóa đơn bán hàng từ hệ thống Thuế. Mỗi hóa đơn chứa một danh sách vật tư/hàng hóa (VTHH). Mỗi dòng VTHH bên Thuế cần được mapping sang một `MaterialGoods` tương ứng đang tồn tại trong database nội bộ của phần mềm.

Vấn đề hiện tại là tên VTHH giữa hai hệ thống có thể khác nhau đáng kể dù bản chất là cùng một mặt hàng.

Ví dụ:

```text
Thuế:        "XM HT PCB40 50KG"
Phần mềm:    "Xi măng Hà Tiên PCB 40 - Bao 50kg"

Thuế:        "Thép cây HP phi 10"
Phần mềm:    "Thép Hòa Phát D10"

Thuế:        "Nước Lavie chai 500ml"
Phần mềm:    "Nước khoáng Lavie 0.5L"
```

Cách hiện tại (`dbtservice`, `SyncInvoiceServiceImpl.findAllMaterialGoodsMap`) mới chỉ xử lý được exact-match sau khi chuẩn hoá bỏ dấu — case giống hệt nhau sau normalize thì match được, còn lại rơi vào `LIKE '%text%'` thủ công hoặc user tự map tay trên UI. Hướng phát triển mới **thay thế hoàn toàn** bước exact-match SQL này (mục 0.6) bằng một module/service mới, chạy cho **mọi item** (không còn điều kiện "chỉ khi rỗng"), có khả năng:

1. Tự động tìm VTHH tương ứng trong database nội bộ.
2. Hiểu được các cách viết khác nhau nhưng cùng ngữ nghĩa.
3. Không phụ thuộc hoàn toàn vào thứ tự từ.
4. Xử lý viết tắt, alias, typo, đơn vị và thuộc tính kỹ thuật.
5. Học từ các lần người dùng mapping thủ công trước đó.
6. Tận dụng lịch sử ở nhiều cấp: user, company, đối tác/nhà cung cấp.
7. **Luôn trả về Top-K candidate theo độ liên quan, VÀ luôn tự động fill sẵn candidate Top-1 làm lựa chọn mặc định — trong MỌI trường hợp có candidate, không phân biệt độ tin cậy cao hay thấp** (mục 19 cập nhật). Độ tin cậy chỉ quyết định mức cảnh báo/UI (AUTO_MATCHED vs SUGGESTED), không quyết định có fill hay không — chỉ khi không có candidate nào mới thực sự để trống (UNMATCHED).
8. Ghi nhận lựa chọn của người dùng làm feedback để cải thiện các lần sau — kể cả khi user giữ nguyên Top-1 đã pre-fill lẫn khi user đổi sang candidate khác trong danh sách Top-K.

---

## 2. Bản chất kỹ thuật của bài toán

Đây không chỉ là search text mà là sự kết hợp của:

- Information Retrieval.
- Semantic Search.
- Entity Matching / Entity Resolution.
- Record Linkage.
- Personalized Ranking.
- Learning from Feedback.
- Recommendation dựa trên hành vi.

Có thể gọi module này là:

> **Material Goods Matching Engine**

hoặc đầy đủ hơn:

> **Personalized Hybrid Information Retrieval for Material Goods Mapping**

---

## 3. Input và Output

### 3.1. Input

Input là một danh sách hóa đơn bán hàng:

```java
List<SalesInvoiceTaxDTO>
```

Mỗi hóa đơn có:

```java
class SalesInvoiceTaxDTO {
    String invoiceId;
    String invoiceNo;
    String partnerTaxCode;
    String partnerName;
    LocalDate invoiceDate;
    List<TaxMaterialItemDTO> items;
}
```

Một dòng hàng hóa:

```java
class TaxMaterialItemDTO {
    String externalItemId;
    String itemName;
    String unitName;
    BigDecimal quantity;
    BigDecimal unitPrice;
    BigDecimal amount;
    String itemCode;
}
```

Không phải field nào cũng bắt buộc phải có, nhưng càng nhiều metadata thì khả năng matching càng tốt.

> **Đối chiếu thực tế**: trong dbtservice, dữ liệu đầu vào tương đương hiện có tên `SABillTaxMaterialGoodsDTO` (field `description` đóng vai trò như `itemName`). DTO ở mục này chỉ minh hoạ cấu trúc mong muốn — khi implement, module mới nên nhận danh sách string mô tả (hoặc DTO thật đã có) của các item mà `findAllMaterialGoodsMap` chưa match được, thay vì định nghĩa lại một DTO hóa đơn hoàn toàn mới trùng lặp với dữ liệu đã có.

### 3.2. Output

Output vẫn giữ cấu trúc theo hóa đơn:

```java
List<InvoiceMatchingResultDTO>
```

> **Cập nhật (mục 19)**: `matchedMaterialGoodsId` giờ **luôn có mặt** khi `candidates` không rỗng — kể cả ở status `SUGGESTED` (trước đây chỉ `AUTO_MATCHED` mới có field này). `candidates` (Top-K) cũng **luôn trả kèm**, kể cả khi status là `AUTO_MATCHED`, để FE luôn có sẵn danh sách cho user đổi lựa chọn nếu cần, không chỉ khi `SUGGESTED`.

Ví dụ:

```json
[
  {
    "invoiceId": "INV001",
    "items": [
      {
        "externalItemName": "XM HT PCB40 50KG",
        "status": "AUTO_MATCHED",
        "matchedMaterialGoodsId": 1001,
        "confidence": 0.982,
        "source": "COMPANY_PARTNER_HISTORY",
        "candidates": [
          { "materialGoodsId": 1001, "materialGoodsCode": "VT005", "materialGoodsName": "Xi măng Hà Tiên PCB40 50kg", "score": 0.982 },
          { "materialGoodsId": 1009, "materialGoodsCode": "VT006", "materialGoodsName": "Xi măng Hà Tiên PCB30 50kg", "score": 0.640 }
        ]
      },
      {
        "externalItemName": "Thep HP D10",
        "status": "SUGGESTED",
        "matchedMaterialGoodsId": 2001,
        "confidence": 0.901,
        "candidates": [
          {
            "materialGoodsId": 2001,
            "materialGoodsCode": "VT001",
            "materialGoodsName": "Thép Hòa Phát D10",
            "score": 0.901
          },
          {
            "materialGoodsId": 2002,
            "materialGoodsCode": "VT002",
            "materialGoodsName": "Thép Hòa Phát D12",
            "score": 0.731
          }
        ]
      },
      {
        "externalItemName": "abc xyz không rõ nghĩa",
        "status": "UNMATCHED",
        "matchedMaterialGoodsId": null,
        "confidence": 0.0,
        "candidates": []
      }
    ]
  }
]
```

### 3.3. Trạng thái kết quả

Mỗi item nên có một trong các trạng thái:

```text
AUTO_MATCHED       -- matchedMaterialGoodsId = Top-1, pre-filled, confidence cao, không cần cảnh báo mạnh
SUGGESTED          -- matchedMaterialGoodsId = Top-1, VẪN pre-filled, nhưng UI cần cảnh báo user review
UNMATCHED          -- KHÔNG có candidate nào -- trường hợp DUY NHẤT không pre-fill (matchedMaterialGoodsId = null)
MANUAL_CONFIRMED   -- user đã xác nhận (giữ nguyên Top-1 hoặc đổi sang candidate khác) -- ghi qua Feedback (mục 24)
```

**Khác biệt quan trọng so với thiết kế trước** (mục 19): trước đây chỉ `AUTO_MATCHED` mới có `matchedMaterialGoodsId`; `SUGGESTED` chỉ trả `candidates` để user tự chọn, không pre-fill gì. Nay **cả `AUTO_MATCHED` lẫn `SUGGESTED` đều pre-fill Top-1** — khác biệt giữa hai status chỉ còn là mức độ tin cậy/cảnh báo hiển thị trên UI, không phải có-fill-hay-không.

---

## 4. Các case cần xử lý

### Case 1: Matching theo thói quen

Ví dụ user/company trước đây đã nhiều lần map:

```text
"XM HT PCB40" -> VT001
```

Lần sau query tương tự xuất hiện thì ưu tiên VT001.

Kỹ thuật:

- Mapping Memory.
- Frequency.
- Recency.
- Confidence.
- User habit.
- Company habit.
- Partner-specific habit.

---

### Case 2: Matching theo ngữ nghĩa

```text
Thuế:     "bao xi măng hà tiên loại 40"
DB:       "Xi măng Hà Tiên PCB40"
```

Dùng embedding + vector similarity để tìm candidate gần về ngữ nghĩa.

---

### Case 3: Vừa semantic vừa habit

Semantic search có thể trả:

```text
VT001 = 0.92
VT002 = 0.90
```

Nhưng lịch sử cho thấy user/company chọn VT002 trong 18/20 lần gần nhất.

Reranker sẽ dùng habit score để đưa VT002 lên trên nếu không có xung đột thuộc tính nghiệp vụ.

---

### Case 4: Cùng token nhưng khác thứ tự

```text
A: Xi măng Hà Tiên PCB40 50kg
B: PCB40 50kg xi măng Hà Tiên
```

Không nên dùng Levenshtein toàn chuỗi làm metric chính.

Dùng:

- token set similarity.
- BM25.
- semantic embedding.

---

### Case 5: Gần giống nhưng khác thuộc tính quan trọng

```text
Thép Hòa Phát D10
Thép Hòa Phát D12
```

Semantic similarity có thể rất cao nhưng hai vật tư khác nhau.

Cần extract và validate critical attributes:

```text
D10 != D12
500ml != 1L
20mm != 25mm
PCB30 != PCB40
```

Critical mismatch phải penalty mạnh hoặc reject candidate.

---

### Case 6: Viết tắt / alias

```text
XM -> Xi măng
HT -> Hà Tiên
HP -> Hòa Phát
phi 10 -> D10
0.5L -> 500ml
```

Dùng alias dictionary + normalization.

---

### Case 7: Typo

```text
"ha tin" vs "ha tien"
```

Dùng:

- trigram similarity.
- edit distance.
- fuzzy token matching.

---

### Case 8: Query rất ngắn

```text
D10
PCB40
Lavie
```

Không nên quá tin semantic embedding với query quá ngắn.

Điều chỉnh trọng số theo loại query:

```text
short query -> lexical + attribute weight cao
long descriptive query -> semantic weight cao hơn
```

---

### Case 9: Habit thay đổi theo thời gian

Mapping 6 tháng trước không nên có trọng số bằng mapping hôm nay.

Dùng time decay:

```text
weight = exp(-lambda * age)
```

---

### Case 10: Cold start

Không có lịch sử user:

```text
User habit không có
-> dùng Company habit
-> dùng Partner + Company habit
-> nếu không có tiếp thì Pure Retrieval
```

---

## 5. Kiến trúc tổng thể

> Toàn bộ pipeline dưới đây chạy trong **Material Matching Service** — service riêng, tách khỏi dbtservice (mục 0.6/6) — và được gọi (qua gRPC, từ dbtservice) cho **mọi item**, không còn điều kiện "chỉ khi exact-match rỗng" như quyết định trước đó (mục 0.6 đã cập nhật). `findAllMaterialGoodsMap` (mục 0.2) không còn tự chạy exact-match SQL nữa — exact match giờ là một retrieval signal bên trong pipeline này (Exact Retriever, mục 12.2).

```text
                        TAX API
                           |
                  List<SalesInvoice>
                           |
                           v
                +-----------------------+
                | Material Matching API |
                +-----------+-----------+
                            |
                    Batch Preprocessing
                            |
              +-------------+-------------+
              |                           |
              v                           v
      Mapping Memory                 Retrieval Engine
      (Bulk SELECT SQL Server              |
       theo key, gộp batch — mục 0.7/27)   +----------+----------+
              |               |          |          |
              |               v          v          v
              |             BM25       Fuzzy      Semantic
              |          (Qdrant sparse) (Qdrant payload) (Qdrant dense)
              |                                      |
              |                                   Qdrant
              |                                      |
              +----------------+---------------------+
                               |
                               v
                        Candidate Union
                               |
                               v
              Bulk SELECT SQL Server WHERE ID IN (...) (gộp theo batch, MỚI — mục 0.7/35)
                               |
                               v
              Attribute / Rule Filter (dùng data vừa Bulk SELECT — mục 14)
                               |
                               v
              Cross-Encoder Reranker (MỚI — AITeamVN/Vietnamese_Reranker, chỉ trên shortlist
              Top 20-50 còn lại sau Attribute Filter — mục 15.1)
                               |
                               v
                        Feature Scoring
                               |
                               v
                       Personalized Reranker
                               |
                               v
                        Confidence Layer
                    +----------+----------+
                    |          |          |
                    v          v          v
                  AUTO      SUGGEST    UNMATCHED
                               |
                               v
                          User selects
                               |
                               v
              Feedback History (ghi SQL Server — write path, không ảnh hưởng latency match-time)
                               |
                  +------------+-------------+
                  |                          |
                  v                          v
       Mapping Memory Cache (refresh)    Training Data
```

---

## 6. Kiến trúc triển khai

**Cập nhật quyết định** (xem mục 0.6): module mới triển khai ngay từ đầu như **service riêng, độc lập** — gọi là **Material Matching Service** — tách khỏi cả dbtservice lẫn BE `ebweb200`, thay vì nằm trong dbtservice như quyết định ban đầu. dbtservice chỉ giữ vai trò **orchestrator/caller mỏng**: `findAllMaterialGoodsMap` không còn tự chạy exact-match SQL nữa (mục 0.6 điểm 1) — nó forward **toàn bộ item, luôn luôn, không điều kiện** sang Material Matching Service qua **gRPC**.

```text
Angular / Client
      |
      v
BE (ebweb200) — proxy passthrough (không đổi, xem mục 0.3)
      |
      v
dbtservice
      |
      +-- SyncInvoiceServiceImpl.findAllMaterialGoodsMap (endpoint/signature giữ nguyên, nhưng thân hàm
      |   giờ KHÔNG còn exact-match SQL — chỉ lấy toàn bộ description rồi forward, xem mục 0.6/23)
      |         |
      |         +-- MaterialGoodsMatchingGrpcClient (MỚI, trong dbtservice — mirror pattern
      |             PPBillTaxGrpcClientImpl/SABillTaxGrpcClientImpl hiện có) — gọi cho MỌI item,
      |             không còn điều kiện "rỗng mới gọi"
      |                          |
      |                          | gRPC (.proto mới, xem mục 22)
      |                          v
      |            +----------------------------------+
      |            |  Material Matching Service (MỚI) |
      |            |  — deploy unit riêng, JVM riêng — |
      |            +----------------------------------+
      |                          |
      |            +--(match-time, đọc)--> Qdrant (candidate + payload gọn, chỉ đủ retrieval/filter)
      |            +--(match-time + Outbox indexing)--> BGE-M3 Embedding Service (Python, MỚI — mục 7)
      |            +--(Bulk SELECT Mapping Memory/Alias theo key + shortlist attribute + write
      |               feedback + Outbox worker)--> SQL Server (datasource riêng)
      |
      +------ SQL Server (EASYBOOKS134/EASYBOOKS — dbtservice vẫn giữ nguyên datasource riêng của nó
      |                     cho nghiệp vụ đồng bộ thuế/GDT khác, KHÔNG còn dùng cho luồng match nữa —
      |                     mục 0.7 nay áp dụng tuyệt đối, không còn ngoại lệ)
      |
      +------ (không còn kết nối trực tiếp gì thêm tới Qdrant từ phía dbtservice —
                các kết nối đó chuyển hết sang Material Matching Service)
```

Material Matching Service kết nối trực tiếp tới:

```text
Qdrant                — vector + payload gọn (chỉ đủ retrieval/filter), đọc match-time (mục 0.7, mục 9)
BGE-M3 Embedding      — service MỚI (Python, FastAPI + FlagEmbedding, mục 7), gọi qua HTTP nội bộ để
Service                 lấy dense+sparse vector — dùng lúc match-time (embed query) VÀ lúc Outbox
                         worker index MaterialGoods mới/sửa vào Qdrant (mục 25)
Cross-Encoder         — service MỚI (mục 7/15.1) — `AITeamVN/Vietnamese_Reranker`, nhận cặp (query,
Reranker Service        candidate text) trả relevance score, chỉ gọi trên shortlist Top 20-50 sau
                         Candidate Union + Attribute Validation (mục 13/14), KHÔNG chạy cho toàn bộ
                         catalog. Có thể host CHUNG process/container với BGE-M3 Embedding Service.
SQL Server            — EASYBOOKS134/EASYBOOKS, datasource RIÊNG của Material Matching Service (không
                         dùng chung datasource với dbtservice) — dùng để: **Bulk SELECT Mapping Memory
                         / Alias theo key** (mục 12.1/8.4/27, MỚI — thay thế Redis), ghi feedback
                         (mục 24), chạy Outbox worker (đọc OutboxEvent, mục 25), full reindex (mục 26),
                         và Bulk SELECT MaterialGoods cho shortlist sau Candidate Union (mục 14/35).
                         Retrieval toàn catalog (Exact/Lexical/Fuzzy/Semantic) vẫn KHÔNG query SQL —
                         ràng buộc mục 0.7 chỉ cấm quét toàn catalog, không cấm tra cứu theo key hay
                         bulk-resolve theo ID.
```

```text
Server topology (có thể tách máy hoặc host chung tuỳ hạ tầng thực tế):

dbtservice.war                       Material Matching Service (jar/war riêng)
|                                     |
+-- SQL Server (datasource riêng,    +-- SQL Server (datasource riêng — Mapping Memory/Alias theo
|   cho nghiệp vụ GDT khác — KHÔNG      key, ghi feedback, Outbox worker, bulk-resolve shortlist)
|   còn dùng cho match nữa)          +-- Qdrant container (đọc match-time — retrieval toàn catalog)
+-- gRPC client (gọi Matching        +-- gRPC server (nhận request từ dbtservice)
    Service cho MỌI item, luôn)      +-- HTTP client (RestTemplate) --> ML Inference Service(s) bên dưới

                                     ML Inference Service (deploy unit thứ 3, Python — không phải
                                     Spring Boot/JVM, xem mục 7) — 2 model, có thể chung 1 process:
                                     |
                                     +-- BGE-M3 Embedding  (FlagEmbedding, dense+sparse — mục 7/9)
                                     +-- Vietnamese_Reranker (sentence-transformers CrossEncoder — mục 7/15.1)
                                     +-- chạy CPU (hoặc GPU nếu có) — có thể host cùng máy Material
                                         Matching Service hoặc máy riêng nếu cần scale độc lập
```

BE (`ebweb200`) không cần thay đổi hạ tầng lẫn code — vẫn tiếp tục forward request/response y như hiện tại qua `TaxSyncService`/`PriorityController`, không biết gì về Material Matching Service.

dbtservice đã có tiền lệ tách entity qua gRPC (`PPBillTax`/`SABillTax`, `.proto` + `@GrpcClient`) — Material Matching Service áp dụng đúng pattern đó ngay từ đầu, không phải chờ tới khi cần "tách sau" như bản kế hoạch gốc từng đề xuất ở mục 41 (mục đó nay chỉ còn giá trị tham khảo, xem ghi chú ở đầu mục 41).

---

## 7. Công nghệ đề xuất

### Backend

```text
Java 11 (ràng buộc thực tế của dbtservice/BE — không dùng record, sealed class, pattern-matching switch...)
Spring Boot 2.5.5 — dùng cho CẢ HAI: dbtservice (đã có sẵn, chỉ thêm gRPC client) VÀ Material Matching
                    Service (deploy unit mới, cùng version để nhất quán stack, xem mục 6)
Spring Data JPA (Material Matching Service dùng cho datasource riêng của nó — MappingHistory/Memory/
                 Alias/Outbox, xem mục 8)
Spring Scheduler (Outbox worker + reindex job, chạy trong Material Matching Service)
Spring Transaction
gRPC + Protobuf (`.proto`) — hợp đồng giao tiếp dbtservice -> Material Matching Service, theo đúng
                 pattern @GrpcClient/@GrpcService đã có tiền lệ (PPBillTax/SABillTax) trong dbtservice
RestTemplate (Material Matching Service dùng để gọi BGE-M3 Embedding Service nội bộ, mục 6/7 — không
              dùng cho giao tiếp dbtservice<->Matching Service nữa, chỗ đó đã chuyển sang gRPC)
```

### Database nghiệp vụ

```text
Microsoft SQL Server
```

Dùng để lưu:

- MaterialGoods.
- Invoice data nếu cần.
- MappingHistory.
- MappingMemory.
- Alias dictionary.
- Outbox events.

### Vector Database

```text
Qdrant
```

Vai trò:

- lưu vector embedding của MaterialGoods.
- nearest-neighbor search.
- filter theo company/category nếu cần.

Không phải source of truth.

### Embedding

> **Quyết định đã chốt**: chọn **Hướng B - Local embedding model**, model cụ thể là **`BAAI/bge-m3`** — multilingual (hỗ trợ tiếng Việt), ~568M tham số, cho **dense (1024-dim) + sparse (lexical weight) trong cùng 1 lần forward**, khớp trực tiếp yêu cầu hybrid dense+sparse ở mục 9/12.5 mà không cần tự dựng thêm pipeline BM25/lexical riêng.

#### Hướng A - External embedding API (không chọn)

Spring Boot gọi API embedding.

Ưu điểm: dễ triển khai, không phải quản lý model, chất lượng model tốt.

Nhược điểm: chi phí request, phụ thuộc network, **dữ liệu gửi ra ngoài** — đây là lý do chính không chọn hướng này, vì tên VTHH/MaterialGoods là dữ liệu nghiệp vụ nội bộ.

#### Hướng B - Local embedding model (đã chọn — BAAI/bge-m3)

Java 11/Spring Boot không có runtime tốt để chạy trực tiếp model transformer trong JVM, nên tách thành **một service inference riêng, chạy local/tự host** (Python, dùng thư viện chính chủ `FlagEmbedding` của BGE-M3 — hỗ trợ native cả dense lẫn sparse trong 1 lần gọi model). Đây cũng là lý do chọn phương án này thay vì serve qua Ollama — Ollama chỉ trả về dense vector qua API embeddings của nó (kiến trúc llama.cpp không expose lexical weight/sparse của BGE-M3), sẽ mất đúng lợi thế "1 model, 2 vector" là lý do chính chọn BGE-M3.

```text
BGE-M3 Embedding Service (Python, FastAPI + FlagEmbedding — service riêng, KHÔNG phải Spring Boot)
  endpoint: POST /embed   { "texts": [...] }  ->  { "dense": [[...]], "sparse": [{token_id: weight}] }
  batch endpoint để dùng đúng nguyên tắc "không embed từng dòng riêng" (mục 20/35)
  chạy CPU (568M tham số, batch processing không cần latency ms-level) hoặc GPU nếu server có sẵn
  Material Matching Service gọi qua RestTemplate (mục 7, Backend) — HTTP nội bộ trong mạng công ty,
  KHÔNG phải "External embedding API" của Hướng A vì team tự host/kiểm soát toàn bộ service này
```

Ưu điểm: dữ liệu không ra ngoài, không mất phí theo request, kiểm soát hạ tầng, tận dụng được sparse native của BGE-M3 (đỡ 1 tầng lexical/BM25 tự xây).

Nhược điểm: RAM/CPU cao hơn, deployment nặng hơn — thêm một deploy unit Python ngoài stack Java hiện có (xem topology cập nhật ở mục 6).

Interface abstraction (giữ nguyên tinh thần mục 42 nguyên tắc 14 — để đổi model/provider sau này không phải sửa code gọi), mở rộng so với bản gốc để chở được cả dense lẫn sparse:

```java
public interface EmbeddingProvider {
    EmbeddingResult embed(String text);
    List<EmbeddingResult> embedBatch(List<String> texts);   // ưu tiên dùng bản batch (mục 20/35)
}

public class EmbeddingResult {
    float[] denseVector;                 // 1024-dim, BGE-M3 dense output
    Map<Integer, Float> sparseVector;     // token_id -> weight, BGE-M3 lexical weight — dùng thẳng
                                          // cho sparse vector Qdrant (mục 9/12.5), không tự tính BM25 riêng
}
```

`LocalEmbeddingProvider` (mục 22.2) implement interface này, gọi HTTP sang BGE-M3 Embedding Service. `RemoteEmbeddingProvider` (Hướng A) vẫn giữ trong package như lựa chọn dự phòng đúng tinh thần abstraction, dù không phải phương án đang triển khai.

### Reranker (Cross-Encoder) — bổ sung mới

> **Quyết định đã chốt**: thêm một tầng **neural reranker** dùng model **`AITeamVN/Vietnamese_Reranker`** (cross-encoder tiếng Việt, cùng nhóm tác giả với `Vietnamese_Embedding`) — chi tiết cơ chế và vị trí trong pipeline xem mục 15.1. Lý do dùng model khác họ với bi-encoder retrieval (bge-m3): bước rerank là **quyết định cuối cùng** trước khi auto-fill Top-1 (mục 19), nên ưu tiên chất lượng tiếng Việt cao nhất đo được (Accuracy@1 = 0.794, cao nhất trong các lựa chọn đã so sánh) hơn là tính nhất quán "cùng họ model" với bi-encoder.

Serving: model dạng `sentence_transformers.CrossEncoder`, nhận input là **cặp (query, candidate text)** và trả về 1 điểm relevance — khác hẳn API "1 text vào, 1 vector ra" của embedding model, nên **không serve được qua Ollama** (đã loại ở bước chọn embedding, mục 7 phần Embedding). Đóng gói cùng cách với BGE-M3: Python service (FastAPI + `sentence-transformers`), expose endpoint dạng batch:

```text
POST /rerank   { "query": "...", "candidates": ["...", "..."] }  ->  { "scores": [0.91, 0.34, ...] }
```

Có thể **host chung container/process** với BGE-M3 Embedding Service (cả hai đều là Python, cùng nhóm hạ tầng ML nội bộ) để đỡ thêm 1 deploy unit — chỉ tách máy riêng nếu sau này tải lớn tới mức cạnh tranh tài nguyên với embedding (xem topology mục 6).

### Search lexical

Có thể bắt đầu implement trong Java/SQL thay vì dựng Elasticsearch ngay.

Các kỹ thuật:

- token overlap.
- Jaccard similarity.
- trigram similarity.
- normalized edit distance.
- alias expansion.

Nếu khối lượng dữ liệu tăng rất lớn, có thể thêm Elasticsearch/OpenSearch cho BM25.

---

## 8. Data Model

### 8.1. MaterialGoods

Giữ nguyên bảng nghiệp vụ hiện tại — entity thật nằm trong `core.eb.model.domain.MaterialGoods` (jar dùng chung `core-model.jar`, BE và dbtservice cùng import), module Matching Engine chỉ đọc/tham chiếu, **không** định nghĩa lại entity này.

DDL thật (`dbchangelog_real:6884`, repo BE) — `ID` là `uniqueidentifier` (UUID), không phải số:

```text
MaterialGoods
------------------------------------
ID (uniqueidentifier)
CompanyID (uniqueidentifier)
BranchID
MaterialGoodsCategoryID
MaterialGoodsCode nvarchar(50)
MaterialGoodsName nvarchar(512)
MaterialGoodsType
UnitID
RepositoryID
IsActive
IsSecurity
Description
ExtraAttributes nvarchar(max)
...
```

Bảng đã có sẵn **SQL Server full-text index** trên `(MaterialGoodsCode, MaterialGoodsName)` (`dbchangelog_real:6942`) — chưa code nào dùng, nên tận dụng cho lexical retrieval (mục 12.5) trước khi cần Qdrant.

---

> **Lưu ý vị trí vật lý cho các bảng mới ở mục 8.2-8.5**: dbtservice chỉ dùng Liquibase cho bảng auth/user JHipster của riêng nó — các bảng nghiệp vụ thật (bao gồm `MaterialGoods`) không nằm trong quyền quản lý migration của dbtservice. Các bảng mới (`MaterialGoodsMappingHistory`, `MaterialGoodsMappingMemory`, `MaterialAlias`, `OutboxEvent`) phải tạo trong **cùng SQL Server DB** (`EASYBOOKS134`/`EASYBOOKS`... theo từng company/group) nơi `MaterialGoods` đang nằm, và đi qua đúng quy trình migration thủ công hiện có của BE (`dbchangelog/table/`, DBA quản lý ở prod — xem CLAUDE.md mục 6) — dù code đọc/ghi các bảng này nằm ở **Material Matching Service** (service riêng, không phải dbtservice — xem mục 6), qua datasource riêng của chính service đó.

### 8.2. Mapping History

Lưu toàn bộ feedback thực tế.

```text
MaterialGoodsMappingHistory
------------------------------------
ID
CompanyID
UserID
PartnerTaxCode
InvoiceID
ExternalItemID
RawInput
NormalizedInput
MaterialGoodsID
SelectedRank
WasTop1
WasAutoMatched
RetrievalScore
SemanticScore
LexicalScore
HabitScore
FinalScore
CreatedDate
```

Đây là dữ liệu quan trọng nhất cho việc học về sau.

Không nên chỉ lưu:

```text
query -> materialGoodsId
```

Mà nên lưu cả candidate/rank/scores khi có thể.

---

### 8.3. Mapping Memory

Đây là bảng aggregate/cache học từ history để truy vấn nhanh.

```text
MaterialGoodsMappingMemory
------------------------------------
ID
CompanyID
UserID nullable
PartnerTaxCode nullable
QueryFingerprint
MaterialGoodsID
Frequency
WeightedFrequency
Confidence
LastUsedDate
CreatedDate
UpdatedDate
```

Ví dụ:

```text
Company A + MST123 + "xm ht pcb40"
-> VT001
frequency = 37
confidence = 0.97
```

> **Bổ sung (mục 0.7/27 — bỏ Redis)**: bảng này giờ được đọc **trực tiếp** lúc match (Bulk SELECT theo key, gộp batch), không qua cache trung gian — bắt buộc có index đúng theo 3 tầng ưu tiên tra cứu (mục 12.1): `(CompanyID, PartnerTaxCode, QueryFingerprint)`, `(CompanyID, QueryFingerprint)`, `(UserID, QueryFingerprint)`. Chi tiết pattern query xem mục 6 của `material-goods-matching-system-diagram.md`.

---

### 8.4. Alias Dictionary

```text
MaterialAlias
------------------------------------
ID
CompanyID nullable
Alias
CanonicalValue
AliasType
Confidence
Source
CreatedDate
```

Ví dụ:

```text
XM       -> xi mang
HT       -> ha tien
HP       -> hoa phat
PHI 10   -> D10
0.5L     -> 500ml
```

> **Bổ sung (mục 0.7/27 — bỏ Redis)**: bảng này cũng đọc **trực tiếp** lúc match (Bulk SELECT theo danh sách token cần tra của cả batch), không qua cache — cần index `(Alias, CompanyID)` để tránh table scan.

`Source` có thể là:

```text
MANUAL
SYSTEM
LEARNED
```

---

### 8.5. Outbox

```text
OutboxEvent
------------------------------------
ID
AggregateType
AggregateID
EventType
Payload
Status
RetryCount
CreatedDate
ProcessedDate
```

Event:

```text
MATERIAL_GOODS_CREATED
MATERIAL_GOODS_UPDATED
MATERIAL_GOODS_DELETED
```

---

## 9. Dữ liệu trong Qdrant

> **Cập nhật theo mục 0.7 (nới phạm vi)**: payload giờ chỉ cần đủ cho **retrieval/scoring trên toàn catalog** (exact/lexical/fuzzy/semantic, mục 12.1-12.6) và **filter theo tenant** (mục 37) — KHÔNG cần ôm hết mọi field nghiệp vụ như quyết định trước đó nữa. Chi tiết attribute kỹ thuật (dùng cho Attribute Validation, mục 14) và các field hiển thị phụ (tên đơn vị, category...) giờ lấy qua **Bulk SELECT SQL Server** sau khi đã có shortlist (mục 0.7/35) — payload gọn hơn, ít rủi ro lệch dữ liệu khi Outbox chưa kịp đồng bộ 1 field phụ nào đó.

Ví dụ payload (đã gọn lại):

```json
{
  "materialGoodsId": "a0011122-....-uuid",
  "companyId": "b3f1a2c0-....-uuid",
  "version": 23,
  "materialGoodsCode": "VT001",
  "materialGoodsName": "Xi măng Hà Tiên PCB40 50kg",
  "normalizedName": "xi mang ha tien pcb40 50kg",
  "searchText": "xi mang ha tien pcb40 50kg bao",
  "categoryId": 5,
  "aliases": ["xm ht pcb40"]
}
```

So với bản trước, **bỏ khỏi payload**: `unitId`/`unitName` (chỉ cần khi trả kết quả/validate, không cần lúc retrieval) và `attributes` (brand/type/weight — dùng riêng cho Attribute Validation, mục 14) — 2 nhóm field này giờ lấy qua Bulk SELECT SQL Server cho shortlist (mục 35). `categoryId` vẫn giữ lại vì có thể dùng làm Qdrant filter (mục 7 — "filter theo company/category nếu cần").

Vector — cả 2 sinh ra từ **1 lần gọi BGE-M3 Embedding Service** (mục 6/7, `searchText` ở trên là input text đưa vào model):

```text
dense:  [0.012, -0.318, 0.541, ...]        // 1024-dim, BGE-M3 dense output — semantic embedding
sparse: {12: 0.8, 340: 0.4, ...}            // BGE-M3 lexical weight output (token_id -> weight), KHÔNG
                                             // phải tự tính BM25 riêng — cho phép hybrid dense+sparse
                                             // search ngay trong Qdrant, không cần Elasticsearch/SQL
                                             // full-text riêng
```

Payload ở đây **chỉ mang field cần cho retrieval/filter** — không duplicate field không liên quan tới matching (giá vốn, tồn kho, tài khoản kế toán...) lẫn field chi tiết chỉ cần ở bước sau (unit, attribute kỹ thuật) — những field đó lấy trực tiếp từ SQL Server cho shortlist nhỏ (mục 0.7/35), tránh phải giữ 2 bản dữ liệu nghiệp vụ đồng bộ với nhau ở mọi field.

---

## 10. Xây dựng Search Document

Không nên embedding chỉ `MaterialGoodsName`.

Nên build một document hợp nhất:

```text
MaterialGoodsName
MaterialGoodsCode
Brand
Category
Unit
Specification
Aliases
Description
```

Ví dụ:

```text
Xi măng Hà Tiên PCB40 50kg.
Mã VT001.
Thương hiệu Hà Tiên.
Loại PCB40.
Khối lượng 50kg.
Đơn vị bao.
Nhóm xi măng.
Alias: XM HT PCB40.
```

Sau đó embedding cả document này.

---

## 11. Query Processing Pipeline

Input:

```text
"PCB 40 XM HT BAO 50 KG"
```

### Bước 1 - Normalize text

```text
lowercase
unicode normalize
remove unnecessary punctuation
remove duplicated spaces
normalize Vietnamese accents nếu cần cho lexical key
```

Không nhất thiết bỏ dấu ở representation dùng embedding; có thể giữ cả hai representation:

```text
semanticText = "Xi măng Hà Tiên PCB40 50kg"
lexicalKey  = "xi mang ha tien pcb40 50kg"
```

### Bước 2 - Alias expansion

```text
XM -> xi mang
HT -> ha tien
```

Kết quả:

```text
pcb40 xi mang ha tien bao 50kg
```

### Bước 3 - Normalize unit

```text
0.5L -> 500ml
1 kg -> 1000g
phi 10 -> D10
```

### Bước 4 - Tokenize

```text
[pcb40, xi, mang, ha, tien, bao, 50kg]
```

### Bước 5 - Extract attributes

```json
{
  "brand": "ha tien",
  "type": "pcb40",
  "weight": "50kg",
  "unit": "bao"
}
```

---

## 12. Candidate Retrieval

Không nên dùng một thuật toán duy nhất.

Chạy nhiều retriever và hợp nhất kết quả.

### 12.1. Historical / Memory Retriever

> Đọc **trực tiếp** từ bảng `MaterialGoodsMappingMemory` (mục 8.3, mục 0.7/27) — Bulk SELECT theo key (Company/Partner/User + QueryFingerprint), gộp cho cả batch, không qua cache trung gian. Vì đây là tra cứu theo key có index (không phải quét toàn catalog), chi phí ngang với bước Bulk SELECT shortlist (mục 14/35) nên không vi phạm mục 0.7. Ghi/update diễn ra ngay khi feedback được ghi (mục 31) — dữ liệu đọc lần sau luôn mới nhất.

Lookup theo:

```text
Company + Partner + QueryFingerprint
Company + QueryFingerprint
User + QueryFingerprint
```

Ưu tiên:

```text
Company + Partner + Query
>
Company + Query
>
User + Query
>
Pure Retrieval
```

Thứ tự chính xác có thể điều chỉnh theo nghiệp vụ thực tế.

### 12.2. Exact Retriever

Exact match sau normalize — so khớp `normalizedInput` với field `normalizedName` đã index sẵn trong **payload Qdrant** (mục 9), không phải query SQL Server. Đây là nơi **thay thế hoàn toàn** cho exact-match SQL cũ từng nằm trong `findAllMaterialGoodsMap` (mục 0.2) — hàm đó nay không còn tự chạy exact-match nữa, mọi item (kể cả case exact) đều đi qua retriever này (mục 0.6/0.7).

```text
normalizedInput == payload.normalizedName
```

Có thể coi đây là deterministic match — có thể dùng Qdrant filter (exact-match trên payload field) thay vì tính vector similarity.

### 12.3. Token-set / Jaccard

Công thức:

```text
J(A,B) = |A intersect B| / |A union B|
```

Tính trên `payload.searchText`/tokens đã index trong Qdrant (candidate set lấy về từ Qdrant trước, tính Jaccard trong bộ nhớ), không phải query SQL.

Phù hợp với case từ giống nhau nhưng thứ tự khác nhau.

### 12.4. Fuzzy similarity

Có thể kết hợp (tính trong bộ nhớ trên tập candidate đã lấy từ Qdrant, không phải SQL):

```text
Levenshtein normalized score
n-gram overlap
trigram similarity
```

### 12.5. BM25

Dùng **sparse vector của Qdrant** (Qdrant hỗ trợ hybrid dense+sparse search native) để có BM25-like scoring ngay trong cùng một query, thay vì dựng Elasticsearch/OpenSearch riêng hay dùng SQL Server full-text index trực tiếp trong request (mục 0.7). Sparse vector này lấy **trực tiếp từ lexical weight output của BGE-M3** (mục 7/9) — sinh ra cùng lúc với dense vector trong 1 lần gọi Embedding Service, không cần tự cài đặt công thức BM25/TF-IDF riêng. Full-text index sẵn có của `MaterialGoods` (mục 8.1) vẫn hữu ích — nhưng dùng ở bước Outbox/build search document (mục 25), không dùng trực tiếp lúc match.

### 12.6. Semantic Retriever

Flow:

```text
normalized semantic query
-> embedding model
-> query vector
-> Qdrant
-> top N nearest MaterialGoods
```

Ví dụ lấy:

```text
Top 20 hoặc Top 50
```

chứ không lấy đúng một item.

---

## 13. Candidate Union

Các retriever chạy song song:

```text
Memory:
VT001, VT005

Lexical:
VT001, VT002, VT003

Semantic:
VT002, VT001, VT008
```

Union:

```text
VT001
VT002
VT003
VT005
VT008
```

Sau đó mới tính feature đầy đủ và rerank — bao gồm bước Attribute Validation (mục 14) rồi tới Cross-Encoder Reranking (MỚI, mục 15.1) trước khi vào Feature Vector đầy đủ (mục 15).

---

## 14. Attribute Validation

> **Cập nhật (mục 0.7 nới phạm vi)**: attribute dùng ở bước này giờ lấy qua **Bulk SELECT SQL Server** (`WHERE ID IN (...)`, gộp cho cả shortlist Top 20-50/item, không lặp N+1 — mục 35) thay vì bắt buộc phải có sẵn trong payload Qdrant. Vì bước này chạy SAU Candidate Union (mục 13), số lượng ID cần resolve đã nhỏ (không phải toàn catalog), nên 1 round-trip SQL cho cả batch là chấp nhận được.

Đây là tầng bắt buộc để tránh semantic search match nhầm hàng gần giống.

Các attribute có thể gồm:

```text
brand
model
size
diameter
weight
volume
unit
material
specification
category
```

Ví dụ:

```text
Query: Thép Hòa Phát D10
Candidate: Thép Hòa Phát D12
```

Có critical mismatch:

```text
D10 != D12
```

Candidate có thể:

```text
REJECT
```

hoặc:

```text
attributePenalty = very high
```

Nên chia attribute thành:

```text
HARD_ATTRIBUTE
SOFT_ATTRIBUTE
```

Ví dụ:

```text
HARD:
size
model
volume
weight
critical technical spec

SOFT:
category
brand nếu thiếu dữ liệu
unit display text
```

---

## 15. Feature Vector cho từng candidate

Ví dụ candidate VT001 có:

```text
semanticScore
lexicalScore
fuzzyScore
tokenSetScore
exactScore
attributeScore
crossEncoderScore    -- MỚI, xem mục 15.1
userHabitScore
companyHabitScore
partnerHabitScore
frequencyScore
recencyScore
```

Có thể biểu diễn:

```text
X(candidate) = [
  semanticScore,
  lexicalScore,
  fuzzyScore,
  tokenSetScore,
  attributeScore,
  crossEncoderScore,    -- MỚI, xem mục 15.1
  userHabitScore,
  companyHabitScore,
  partnerHabitScore,
  recencyScore,
  frequencyScore
]
```

### 15.1. Cross-Encoder Score (MỚI — bổ sung sau khi chọn embedding model)

> **Quyết định bổ sung**: ngoài bi-encoder (`BAAI/bge-m3`, dùng cho Semantic Retriever mục 12.6), thêm một tầng **neural reranker (cross-encoder)** dùng model **`AITeamVN/Vietnamese_Reranker`** — model tiếng Việt chuyên biệt, cùng nhóm tác giả với `Vietnamese_Embedding`, benchmark Accuracy@1 cao nhất trong các lựa chọn đã so sánh (0.794 trên Legal Zalo 2021).

**Vì sao cần thêm, không chỉ dùng bi-encoder**: bi-encoder (mục 12.6) encode query và candidate **độc lập** rồi so cosine/dot similarity — nhanh, precompute được, nhưng độ chính xác giới hạn vì không "nhìn thấy" cả 2 đoạn text cùng lúc. Cross-encoder encode **cặp (query, candidate) cùng lúc** trong 1 forward pass — chính xác hơn hẳn cho việc phân biệt case gần giống (Case 5, mục 4: "Thép Hòa Phát D10" vs "D12"), nhưng **không precompute được** (phải chạy tại request-time cho từng cặp) nên chỉ áp dụng được lên **shortlist nhỏ**, không phải toàn bộ catalog.

**Khi nào chạy**: sau Candidate Union (mục 13) và Attribute Validation (mục 14) — tức là trên tập candidate đã qua lọc `HARD_ATTRIBUTE` (mục 14), không lãng phí lượt gọi cross-encoder cho candidate chắc chắn sai (D12 khi query là D10 nên đã bị `REJECT`/penalty nặng ở mục 14 rồi). Input lấy Top 20-50 candidate từ Candidate Union (đúng số lượng Semantic Retriever mục 12.6 đã giới hạn).

```text
for candidate in shortlist (sau Attribute Validation):
    crossEncoderScore(candidate) = VietnameseReranker.score(queryText, candidate.searchText)
```

**Attribute Validation vẫn giữ quyền phủ quyết độc lập** (mục 33) — `crossEncoderScore` chỉ là một feature trong Feature Vector, KHÔNG được phép override một `HARD_ATTRIBUTE` mismatch đã bị reject ở mục 14, dù điểm cross-encoder có cao đến đâu.

**Chi phí**: đắt hơn hẳn bi-encoder/lexical (phải chạy per-pair tại request-time) — xem thêm cân nhắc hiệu năng ở mục 35, và fallback khi service này down ở mục 36.

---

## 16. Habit / Preference Model

### 16.1. Không lưu ma trận vật lý ngay từ đầu

Có thể hình dung một sparse matrix:

```text
              VT001  VT002  VT003
User A          20      2      0
User B           0     15      4
```

Nhưng production nên lưu interaction history và aggregate memory.

Matrix được derive khi cần.

### 16.2. Contextual habit

Không chỉ dùng:

```text
User -> MaterialGoods
```

Mà nên dùng:

```text
Company + Partner + QueryPattern -> MaterialGoods
```

hoặc:

```text
User + Company + Partner + QueryPattern -> MaterialGoods
```

Đây gần với contextual recommender hơn collaborative filtering truyền thống.

### 16.3. Frequency

Ví dụ:

```text
"xm ht pcb40" -> VT001: 28 lần
"xm ht pcb40" -> VT002: 2 lần
```

Consistency:

```text
28 / 30 = 0.933
```

### 16.4. Recency

Dùng exponential decay:

```text
recencyWeight = exp(-lambda * age)
```

Mapping gần đây có trọng số cao hơn mapping cũ.

### 16.5. Habit score sơ bộ

Ví dụ:

```text
habitScore =
    consistencyScore
  * recencyWeight
  * log(1 + frequency)
```

Sau đó normalize về [0,1].

---

## 17. Ranking Strategy Version 1

Bắt đầu bằng weighted scoring, dễ explain và dễ tune.

Ví dụ:

```text
FinalScore =
    0.25 * semanticScore
  + 0.25 * crossEncoderScore    -- MỚI (mục 15.1) — tín hiệu chính xác nhất, trọng số cao ngang semantic
  + 0.10 * lexicalScore
  + 0.05 * tokenSetScore
  + 0.15 * attributeScore
  + 0.12 * companyPartnerHabitScore
  + 0.04 * companyHabitScore
  + 0.04 * userHabitScore
```

Trọng số trên chỉ là baseline, không phải giá trị cố định — riêng `crossEncoderScore` nên được cho trọng số đáng kể ngay từ đầu vì đây là tín hiệu chính xác nhất trong toàn bộ feature vector (mục 15.1), đặc biệt quan trọng vì Top-1 giờ luôn auto-fill (mục 19) nên FinalScore càng chính xác càng giảm rủi ro automation bias (mục 33).

Phải tune bằng dữ liệu thực tế.

### Dynamic weighting

Query ngắn:

```text
semanticWeight giảm
lexical/attributeWeight tăng
```

Query dài mô tả tự nhiên:

```text
semanticWeight tăng
```

---

## 18. Ranking Strategy Version 2 - Learning to Rank

Khi đã có đủ MappingHistory có thể chuyển từ hard-coded weights sang model Learning-to-Rank.

Các lựa chọn:

```text
LightGBM Ranker
XGBoost ranking
LambdaMART
```

Training sample:

```text
query = "XM HT PCB40"

candidate VT001 -> selected = 1
candidate VT002 -> selected = 0
candidate VT003 -> selected = 0
```

Feature:

```text
semantic
crossEncoder    -- MỚI (mục 15.1)
lexical
attribute
habit
recency
frequency
partner context
```

Label:

```text
selected candidate = positive
not selected candidate = negative
```

Lợi ích:

- model tự học trọng số.
- phù hợp hơn weighted sum khi dữ liệu tăng.
- có thể optimize NDCG/MRR.

Không nên triển khai LTR ngay từ đầu nếu chưa có feedback data.

---

## 19. Confidence Model

> **Cập nhật quan trọng (theo yêu cầu mới)**: trước đây confidence quyết định **có auto-fill hay không** (chỉ auto-map khi đủ tin cậy, còn lại chỉ trả Top-K để user tự chọn, không pre-fill gì). Quyết định mới: **luôn trả Top-K candidate VÀ luôn tự động fill sẵn Top-1 làm lựa chọn mặc định, trong MỌI trường hợp có ít nhất 1 candidate** — không phân biệt độ tin cậy cao hay thấp. Confidence giờ **không còn quyết định có fill hay không**, mà chỉ quyết định **status/UI treatment** (có cần cảnh báo user review kỹ hay không) và **rank order** (candidate nào lên Top-1).

Không dùng:

```text
vectorScore == 1.0
```

để quyết định status.

Logic mới:

```text
candidates = kết quả từ Candidate Union + Attribute Validation + Reranking (mục 13-18)

if candidates.isEmpty():
    status = UNMATCHED                     // KHÔNG có gì để fill — chỉ case này mới không auto-fill
    matchedMaterialGoodsId = null
else:
    top1 = candidates[0]                   // luôn lấy Top-1 sau rerank, không điều kiện
    matchedMaterialGoodsId = top1.id        // LUÔN fill, bất kể finalScore/margin bao nhiêu
    candidateList = top K candidates (mục 3.2)   // LUÔN trả kèm, kể cả khi status AUTO_MATCHED
    status = decideStatus(top1, candidates) // chỉ quyết định mức cảnh báo, không quyết định có fill
```

`decideStatus` — chỉ còn vai trò phân loại mức độ tin cậy để UI biết nên tô màu/cảnh báo thế nào, KHÔNG còn vai trò gate auto-fill:

### AUTO_MATCHED

```text
finalScore >= 0.94
AND
margin(top1, top2) >= 0.08
AND
no critical attribute conflict
```

→ UI có thể hiển thị đã chọn sẵn, không bắt buộc user phải mở dropdown review (nhưng vẫn có thể đổi sang candidate khác trong `candidates`, mục 3.2).

### SUGGESTED

```text
finalScore < 0.94
OR margin(top1, top2) < 0.08
OR (không rơi vào UNMATCHED)
```

→ Top-1 **vẫn được pre-fill** như AUTO_MATCHED, nhưng UI nên hiển thị rõ đây là gợi ý (không chắc chắn), khuyến khích user rà lại `candidates` trước khi lưu.

### UNMATCHED

```text
candidates.isEmpty()   // Qdrant không trả về candidate nào đạt ngưỡng tối thiểu, hoặc match-time
                        // outage (mục 36) — đây là TRƯỜNG HỢP DUY NHẤT không có gì để auto-fill
```

Threshold AUTO_MATCHED/SUGGESTED phải tune bằng data thật — nhưng khác với thiết kế trước, việc tune threshold này giờ **chỉ ảnh hưởng UI/mức cảnh báo**, không ảnh hưởng việc có auto-fill hay không (auto-fill luôn xảy ra khi có candidate).

Margin vẫn quan trọng để phân loại AUTO_MATCHED vs SUGGESTED — ví dụ:

```text
Top1 = 0.95
Top2 = 0.949
```

vẫn nên xếp vào `SUGGESTED` (không phải `AUTO_MATCHED`) dù Top1 rất cao, để UI cảnh báo user review kỹ — nhưng Top1 (VT001 tương ứng score 0.95) **vẫn được pre-fill** làm `matchedMaterialGoodsId`, khác với thiết kế trước (trước đây case này chỉ trả Top-K, không fill gì).

**Rủi ro cần lưu ý (automation bias)**: vì Top-1 luôn được pre-fill kể cả khi confidence thấp, user có thể có xu hướng chấp nhận luôn giá trị đã điền sẵn mà không kiểm tra kỹ — đặc biệt nguy hiểm với case `SUGGESTED` (mục 33: attribute mismatch nghiêm trọng vẫn có thể lọt vào Top-1 nếu không có candidate nào tốt hơn). UI nên có tín hiệu trực quan (màu, icon cảnh báo) phân biệt rõ AUTO_MATCHED (tin cậy cao) với SUGGESTED (cần review) để giảm rủi ro này.

> **Quyết định UX đã chốt**: đây **không phải** một bước xác nhận bắt buộc/chặn luồng (không popup/modal bắt user phải bấm "confirm" trước khi đi tiếp). Hành vi đúng là: hiển thị sẵn giá trị auto-fill (kèm tín hiệu tin cậy) ngay trên UI, user xử lý invoice như bình thường và **tự quan sát** xem auto-fill có đúng không; nếu sai, user chỉ cần đổi sang candidate khác trong danh sách Top-K (hoặc tìm thủ công) như sửa bất kỳ field nào khác. Việc "check lại" là hành vi tự nhiên trong luồng review invoice, không phải một gate kỹ thuật riêng — nằm ngoài phạm vi backend, nhưng cần note lại cho đội FE để không thiết kế thành popup chặn.

---

## 20. Batch Processing theo hóa đơn

Không xử lý kiểu N+1.

Sai:

```java
for (Invoice invoice : invoices) {
    for (Item item : invoice.getItems()) {
        search(item);
    }
}
```

Nếu 100 hóa đơn có 1.000 dòng:

```text
1000 SQL queries
1000 embedding requests
1000 Qdrant queries
```

Cách đúng:

```text
100 invoices
-> flatten 1000 items
-> batch normalize
-> bulk history lookup (Bulk SELECT MaterialGoodsMappingMemory theo key, gộp batch — mục 0.7/27)
-> loại những item đã có high-confidence memory
-> batch embedding các item còn lại
-> Qdrant batch search (payload gọn — chỉ đủ cho retrieval/filter, mục 9)
-> collect candidate IDs -> shortlist Top 20-50 mỗi item (sau Candidate Union, mục 13)
-> Bulk SELECT SQL Server WHERE ID IN (...) cho TOÀN BỘ shortlist của cả batch (1 round-trip,
   KHÔNG lặp theo từng item — mục 0.7/35) -> lấy attribute/unit/category chi tiết
-> attribute validation (mục 14, dùng dữ liệu vừa Bulk SELECT)
-> batch cross-encoder rerank (MỚI — gộp nhiều cặp (query, candidate) thành 1 request /rerank
   tới Vietnamese_Reranker Service, mục 15.1 — KHÔNG gọi từng cặp riêng lẻ, cùng nguyên tắc
   tránh N+1 như embedding/Qdrant)
-> rerank in memory (kết hợp crossEncoderScore với các feature khác, mục 15/17)
-> regroup về invoice
```

**Cập nhật so với quyết định trước**: bước "bulk SELECT MaterialGoods WHERE ID IN (...)" — từng bị loại bỏ hoàn toàn ở thiết kế trước — nay được **khôi phục lại**, nhưng chỉ áp dụng SAU khi đã có shortlist nhỏ (không phải toàn catalog như bản đề xuất gốc ban đầu), và luôn gộp thành 1 round-trip cho cả batch (mục 0.7 đã làm rõ phạm vi).

---

## 21. Batch Workflow chi tiết

```text
List<SalesInvoice>
        |
        v
Flatten item list
        |
        v
Batch Query Processing
        |
        v
Bulk Mapping Memory Lookup
        |
        +------------------------------+
        |                              |
        v                              v
High confidence                 Unknown / Low confidence
(Bulk SELECT MappingMemory)           |
        |                              v
        |                       Batch Embedding
        |                              |
        |                              v
        |                      Qdrant Batch Search
        |                     (payload gọn, chỉ để retrieval)
        |                              |
        |                              v
        |                      Candidate IDs Union
        |                              |
        |                              v
        |                     Bulk SELECT SQL Server
        |                    (WHERE ID IN (...), gộp cả
        |                     batch — mục 0.7/35, MỚI)
        |                              |
        |                              v
        |                     Attribute Validation
        |                    (dùng data vừa Bulk SELECT)
        |                              |
        |                              v
        |                     Batch Cross-Encoder Rerank
        |                    (MỚI — Vietnamese_Reranker,
        |                     shortlist Top 20-50, mục 15.1)
        |                              |
        |                              v
        |                         Reranking
        |                              |
        +---------------+--------------+
                        |
                        v
                 Confidence Check
                        |
              +---------+---------+
              |         |         |
              v         v         v
             AUTO    SUGGEST   UNMATCHED
                        |
                        v
                    User feedback
```

---

## 22. Cấu trúc project & package

> **Cập nhật theo mục 0.6/6**: vì Matching Engine giờ là **service riêng** (Material Matching Service), không còn nằm trong `vn.softdreams.dbtservice`, cấu trúc dưới đây tách làm 2 phần: (a) phần nhỏ thêm vào dbtservice (gRPC client, gọi cho **mọi item**, không còn điều kiện "rỗng mới gọi"), và (b) toàn bộ logic thật nằm trong project mới, độc lập.

### 22.1. Phần thêm vào dbtservice (tối thiểu)

```text
vn.softdreams.dbtservice.service.matching        (chỉ còn 1 client mỏng, KHÔNG chứa logic matching)
+-- MaterialGoodsMatchingGrpcClient.java          (mirror PPBillTaxGrpcClientImpl/SABillTaxGrpcClientImpl)

vn.softdreams.dbtservice.grpc (hoặc package gRPC stub đã có sẵn cho PPBillTax/SABillTax, tái dùng cấu hình channel)
+-- (channel config trỏ tới Material Matching Service, theo đúng cách cấu hình @GrpcClient hiện có)
```

`SyncInvoiceServiceImpl.findAllMaterialGoodsMap` gọi `MaterialGoodsMatchingGrpcClient` thay vì gọi thẳng một Spring bean `MaterialGoodsMatchingService` in-process (xem mục 23). Không còn `BatchMatchingService`/`FeedbackService`/`MappingMemoryService`/`query`/`retrieval`/`ranking`/`embedding`/`vector`/`domain` nào trong dbtservice — toàn bộ chuyển sang mục 22.2.

### 22.2. Project mới: Material Matching Service

Project/repo mới, package gốc đề xuất `vn.softdreams.materialmatchingservice` (theo đúng convention đặt tên `vn.softdreams.<tên service>` như `dbtservice`), Maven/Spring Boot riêng, deploy unit riêng:

```text
vn.softdreams.materialmatchingservice
|
+-- grpc
|   +-- material_matching.proto                   (hợp đồng gRPC — request: TOÀN BỘ descriptions +
|   |                                               MatchingContext; response: Map externalItem -> result, mục 23)
|   +-- MaterialMatchingGrpcService.java           (@GrpcService, implement stub sinh từ .proto —
|                                                    adapter mỏng gọi xuống MaterialGoodsMatchingService)
|
+-- service
|   +-- MaterialGoodsMatchingService.java          (interface, logic giữ nguyên như mục 23)
|   +-- MaterialGoodsMatchingServiceImpl.java
|   +-- BatchMatchingService.java
|   +-- FeedbackService.java
|   +-- MappingMemoryService.java
|
+-- query
|   +-- QueryProcessor.java
|   +-- QueryNormalizer.java
|   +-- AliasExpander.java
|   +-- UnitNormalizer.java
|   +-- AttributeExtractor.java
|   +-- QueryFeatures.java
|
+-- retrieval
|   +-- CandidateRetriever.java
|   +-- HistoricalRetriever.java
|   +-- LexicalRetriever.java
|   +-- FuzzyRetriever.java
|   +-- SemanticRetriever.java
|   +-- CandidateUnionService.java
|
+-- ranking
|   +-- CandidateFeatureService.java
|   +-- AttributeValidator.java
|   +-- CrossEncoderReranker.java          (MỚI — gọi Cross-Encoder Reranker Service, mục 6/7/15.1,
|                                            chỉ chạy trên shortlist sau AttributeValidator)
|   +-- HabitScorer.java
|   +-- WeightedRankingService.java
|   +-- ConfidenceService.java
|
+-- embedding
|   +-- EmbeddingProvider.java             (interface — trả EmbeddingResult{denseVector, sparseVector}, mục 7)
|   +-- RemoteEmbeddingProvider.java       (Hướng A, dự phòng — không dùng mặc định)
|   +-- LocalEmbeddingProvider.java        (ĐANG DÙNG — gọi HTTP sang BGE-M3 Embedding Service, mục 6/7)
|   +-- BgeM3EmbeddingClient.java          (HTTP client cụ thể, RestTemplate — map response BGE-M3
|                                           Embedding Service sang EmbeddingResult)
|
+-- vector
|   +-- QdrantClient.java
|   +-- MaterialGoodsVectorRepository.java
|   +-- VectorIndexService.java
|
+-- domain
|   +-- Candidate.java
|   +-- CandidateFeatures.java
|   +-- MappingResult.java
|   +-- MatchStatus.java
|
+-- repository / repository.impl
|   +-- MappingHistoryRepository(Custom/Impl)
|   +-- MappingMemoryRepository(Custom/Impl)
|   +-- MaterialAliasRepository(Custom/Impl)
|   +-- OutboxRepository(Custom/Impl)          (đọc OutboxEvent do BE ghi, xem mục 25)
|
+-- web.rest
|   +-- MaterialGoodsMappingFeedbackResource.java  (tuỳ chọn — chỉ cần nếu muốn expose REST nội bộ
|                                                    thêm; mặc định Feedback vẫn vào qua dbtservice
|                                                    proxy rồi forward gRPC, xem mục 24)
|
+-- outbox
    +-- OutboxWorkerConfig.java / Scheduler        (đọc OutboxEvent, build search document, gọi
                                                     embedding, upsert Qdrant — chuyển từ dbtservice
                                                     sang đây, xem mục 25)
```

Datasource của Material Matching Service trỏ vào **cùng SQL Server** (`EASYBOOKS134`/`EASYBOOKS`...) nhưng là **connection pool/datasource riêng** của service này — tương tự cách dbtservice hiện có datasource riêng của nó (`DbtRoutingDataSource`) tách biệt với BE, dù cùng trỏ vào 1 DB vật lý.

Khác biệt so với đề xuất gốc (module trong dbtservice):
- `api/`: không cần REST controller mới lộ thẳng ra ngoài cho luồng match chính — entry point vào Material Matching Service là **gRPC**, gọi từ dbtservice (mục 23), không phải REST mới FE gọi trực tiếp.
- `persistence/` gộp vào `repository(.impl)` ngay trong project mới — vì service này có datasource riêng, không dùng chung convention repository của dbtservice.
- Outbox worker (trước đề xuất là package RabbitMQ 4-file trong dbtservice) nay là `outbox/` scheduler ngay trong Material Matching Service, vì service này sở hữu toàn bộ pipeline Qdrant/embedding.

---

## 23. Interface chính (qua gRPC)

> **Cập nhật quan trọng (mục 0.6)**: không còn khái niệm "unresolved/rỗng mới gọi" — `matchUnresolved` (tên gọi cũ, gắn với ý nghĩa "chỉ nhận item chưa match") được đổi thành **`match`**, nhận **TOÀN BỘ description của mọi item**, không filter gì trước khi gửi.

> **Lưu ý (mục 0.2/0.3/0.6)**: mô tả dưới đây là điểm gọi cho **Luồng 2** ("Kết quả xử lý hóa đơn"). **Luồng 1** ("Tạo chứng từ" — quan trọng hơn về nghiệp vụ) có điểm gọi **mới, riêng** (`find-material-goods-by-names`, mục 0.6 điểm 6/24) — cả 2 cùng gọi vào chung một `MaterialGoodsMatchingGrpcClient`/interface `match` mô tả bên dưới, chỉ khác REST endpoint và cách build `List<String> descriptions` đầu vào (Luồng 2 load từ invoiceID, Luồng 1 nhận thẳng từ request).

Điểm gọi vào Material Matching Service cho Luồng 2 nằm **ngay trong hàm hiện có** `SyncInvoiceServiceImpl.findAllMaterialGoodsMap`, giữ nguyên signature/endpoint, nhưng thân hàm không còn logic exact-match SQL cũ (mục 0.6 điểm 1) — chỉ còn việc lấy toàn bộ description rồi gọi thẳng **gRPC client**:

```java
// SyncInvoiceServiceImpl.java (dbtservice) — KHÔNG còn exact-match SQL, chỉ forward
public Map<String, List<MaterialGoodsDTO>> findAllMaterialGoodsMap(List<UUID> saBillTaxIds) {
    List<String> allDescriptions = loadSaBillTaxDescriptions(saBillTaxIds); // đọc như cũ, KHÔNG query MaterialGoods

    // gọi gRPC sang Material Matching Service cho MỌI description — mirror MaterialGoodsMatchingGrpcClient
    // (pattern PPBillTaxGrpcClientImpl/SABillTaxGrpcClientImpl, mục 22.1)
    Map<String, InvoiceMatchingResult> matched =
        materialGoodsMatchingGrpcClient.match(allDescriptions, matchingContext);

    // map matched -> Map<String, List<MaterialGoodsDTO>> theo status AUTO_MATCHED / SUGGESTED / UNMATCHED (mục 3.3)
    return toMaterialGoodsDTOMap(matched);
}
```

Hợp đồng gRPC (`material_matching.proto`, sinh stub cho cả 2 phía — dbtservice là client, Material Matching Service là server):

```protobuf
service MaterialMatchingService {
  rpc Match (MatchRequest) returns (MatchResponse);
  rpc SubmitFeedback (MappingFeedbackRequest) returns (MappingFeedbackResponse);
}

message MatchRequest {
  repeated string descriptions = 1;   // TOÀN BỘ item, không filter — không còn "unmatched_descriptions"
  string company_id = 2;              // uniqueidentifier dạng string
  string user_id = 3;
  string source_system = 4;
}

message MatchResponse {
  map<string, InvoiceMatchingResult> results = 1;  // key = raw description
}
```

Logic xử lý thật (query processing, retrieval, ranking, confidence — mục 9-21) nằm **bên trong Material Matching Service**, interface nội bộ:

```java
// vn.softdreams.materialmatchingservice.service.MaterialGoodsMatchingService — nội bộ, KHÔNG lộ
// ra ngoài như Spring bean cho dbtservice gọi trực tiếp nữa — dbtservice chỉ thấy gRPC stub.
public interface MaterialGoodsMatchingService {

    // Nhận TOÀN BỘ description của invoice — không còn phân biệt "đã match"/"chưa match" ở tầng
    // gọi vào, vì exact-match SQL cũ không còn tồn tại (mục 0.6). Bên trong service này, Exact
    // Retriever (mục 12.2) vẫn xử lý case exact match — chỉ khác nền tảng dữ liệu (Qdrant, không SQL).
    Map<String, InvoiceMatchingResult> match(
        List<String> descriptions,
        MatchingContext context
    );

    void submitFeedback(MappingFeedback feedback);
}
```

`MaterialMatchingGrpcService` (mục 22.2) chỉ là lớp adapter mỏng: nhận request gRPC, gọi `MaterialGoodsMatchingService`, map response về lại message gRPC.

Context (giữ nguyên nội dung, giờ truyền qua field của request gRPC thay vì object Java trong cùng JVM):

```java
public class MatchingContext {
    private UUID companyId;   // MaterialGoods.CompanyID là uniqueidentifier (mục 8.1), không phải Long
    private String userId;
    private String sourceSystem;
}
```

---

## 24. API đề xuất

> **Đính chính (mục 0.3)**: bản trước nhầm cho rằng các endpoint `/api/account-tax-new/**` được gọi "qua BE proxy `POST /api/priority/submit`" — sai, đây là 2 route độc lập, `priority/submit` (Luồng 3) không liên quan tới VTHH. Các endpoint dưới đây được FE gọi trực tiếp theo đúng path `/api/account-tax-new/**`/`/api/material-goods/**` tương ứng, BE chỉ route/proxy theo prefix chứ không đi qua `priority/submit`.

### Match Luồng 2 ("Kết quả xử lý hóa đơn") — KHÔNG cần API mới

Việc match không lộ ra thành API riêng cho luồng này. Nó là nhánh xử lý bên trong endpoint đã có sẵn:

```http
POST /api/account-tax-new/find-material-goods-map
```

FE (`result-invoice.component.ts`) tiếp tục gọi y như cũ, không cần biết có module mới phía sau; không cần base path `/api/material-matching/**` như đề xuất gốc.

### Match Luồng 1 ("Tạo chứng từ") — API mới ở dbtservice, đổi phía gọi ở BE (mục 0.6 điểm 6-7)

```http
POST /api/account-tax-new/find-material-goods-by-names
```

Đặt trong dbtservice, theo cùng convention `/api/account-tax-new/**` của `SyncInvoiceResoures.java`. Nhận `List<String> descriptions` (đúng input contract mà FE `list-invoice.component.ts` đang gửi cho `/api/material-goods/find-all-by-list-name`, mục 0.2b) + `MatchingContext`; trả `List<MaterialGoodsDTO>` (tái dùng DTO từ `core-model.jar`) theo đúng thứ tự/số lượng với `descriptions` đầu vào, `null` cho `UNMATCHED`. BE's `MaterialGoodsResource.findAllByCompanyID()` đổi thành proxy gọi endpoint này (RestTemplate, giống pattern `TaxSyncService`) thay vì tự query `materialGoodsRepository`. Chỉ áp dụng cho biến thể bán hàng (SA) ở đợt 1 — biến thể `-ppservice` (mua hàng) giữ nguyên hành vi cục bộ cũ cho tới đợt 2.

### Feedback — API mới, đặt cạnh endpoint match hiện có

```http
POST /api/account-tax-new/material-goods-mapping-feedback
```

Đặt trong `dbtservice`, theo đúng convention (`/api/account-tax-new/**`) của `SyncInvoiceResoures.java`. FE gọi trực tiếp theo path này (không qua `priority/submit`) — **không đổi** so với bản trước, vì đây chính là điểm giữ nguyên URL để FE không cần biết gì về Material Matching Service. dbtservice nhận request REST này, nhưng bên trong **forward sang Material Matching Service qua gRPC** (`SubmitFeedback` RPC, mục 23) thay vì tự ghi SQL Server — Material Matching Service mới là nơi ghi `MaterialGoodsMappingHistory` và cập nhật `MaterialGoodsMappingMemory` (mục 25), qua datasource riêng của nó (mục 22.2).

Request (companyId/selectedMaterialGoodsId dùng UUID — khớp kiểu `uniqueidentifier` thật của `MaterialGoods`, không phải Long/Int như ví dụ minh hoạ ban đầu):

```json
{
  "companyId": "b3f1a2c0-....-uuid",
  "userId": "u100",
  "invoiceId": "INV001",
  "externalItemId": "1",
  "rawInput": "XM HT PCB40 50KG",
  "selectedMaterialGoodsId": "a0011122-....-uuid",
  "presentedCandidates": ["a0011122-....-uuid", "a0022233-....-uuid", "a0055566-....-uuid"]
}
```

---

## 25. Đồng bộ SQL Server và Qdrant

> **Lưu ý quan trọng**: Outbox worker (đọc `OutboxEvent`, build search document, gọi embedding, upsert Qdrant) chạy trong **Material Matching Service** (service riêng, không phải dbtservice nữa — xem mục 6/22.2), qua datasource riêng của chính service đó. Nhưng điểm `INSERT OutboxEvent` phải đặt ở **mọi nơi `MaterialGoods` được tạo/sửa** — và màn hình CRUD `MaterialGoods` chính (60+ API `/material-goods/**`) lại nằm ở **BE `ebweb200`** (`MaterialGoodsServiceImpl`), không phải dbtservice hay Material Matching Service (dbtservice chỉ bulk-upsert `MaterialGoods` từ luồng đồng bộ hoá đơn qua `save-list-material-good`). Vì vậy đây là **một thay đổi thực sự cần ở BE** (thêm `INSERT OutboxEvent` trong cùng transaction khi tạo/sửa `MaterialGoods`), khác với luồng match/feedback ở mục 24 — chỗ đó BE không cần đổi gì. Cần làm rõ với team BE trước khi triển khai Outbox.

SQL Server là source of truth.

Qdrant là search index.

Không dùng distributed transaction giữa SQL Server và Qdrant.

### Outbox Pattern

Trong cùng transaction SQL:

```text
UPDATE MaterialGoods
+
INSERT OutboxEvent
+
COMMIT
```

Worker trong chính Spring Boot (Material Matching Service) đọc Outbox:

```text
PENDING
-> load MaterialGoods
-> build search document (mục 10, searchText)
-> generate embedding -- gọi BGE-M3 Embedding Service (mục 6/7), 1 lần gọi ra CẢ dense lẫn sparse
-> upsert Qdrant (dense + sparse + payload gọn — chỉ đủ retrieval/filter, mục 9)
-> mark DONE
```

Qdrant lỗi:

```text
Outbox giữ PENDING/FAILED
-> retry sau
```

Không bắt buộc tách sync worker thành service riêng.

---

## 26. Rebuild Vector Index

Bắt buộc có cơ chế rebuild toàn bộ Qdrant từ SQL Server.

Dùng khi:

- đổi embedding model.
- thay dimension vector.
- Qdrant mất dữ liệu.
- thay search document format.
- migrate cluster.

Flow:

```text
SQL Server MaterialGoods
-> đọc batch theo ID
-> build search document
-> batch embedding
-> batch upsert Qdrant
```

Không nên dùng OFFSET lớn.

Dùng keyset pagination:

```sql
SELECT TOP (@batchSize) *
FROM MaterialGoods
WHERE ID > @lastId
ORDER BY ID
```

---

## 27. Mapping Memory / Alias — đọc trực tiếp SQL Server, không dùng cache trung gian

> **Cập nhật — bỏ Redis khỏi kiến trúc**: bản trước dùng Redis làm cache bắt buộc cho Mapping Memory và Alias dictionary, với lý do "đây là 2 nguồn dữ liệu cần ở bước retrieval toàn catalog, nơi không được đụng SQL". Nhận định đó đúng một nửa: đúng là 2 nguồn này cần ở bước retrieval ban đầu, nhưng SAI ở chỗ coi tra cứu theo key (Company/Partner/User + QueryFingerprint, hoặc Alias text) tương đương "đụng SQL lúc quét toàn catalog" — đây là 2 việc khác hẳn nhau về chi phí (mục 0.7 đã làm rõ lại). Tra cứu theo key có index thì Bulk SELECT SQL Server một lần cho cả batch đã đủ rẻ, không cần thêm một tầng hạ tầng riêng chỉ để tiết kiệm một round-trip vốn đã rẻ.

Quyết định mới: **Mapping Memory (mục 8.3) và Alias dictionary (mục 8.4) đọc trực tiếp từ SQL Server, Bulk SELECT gộp theo batch** (không lặp N+1) — không qua Redis, không qua Caffeine, không cache gì cả.

Lý do bỏ hẳn cache thay vì đổi sang cache khác (vd Caffeine cục bộ):

```text
- Bớt một hạ tầng phải cài đặt/vận hành/backup/theo dõi (Redis instance, dù tái dùng cái đã có cho GDT
  token pool, vẫn phải theo dõi resource contention/eviction — rủi ro đã ghi nhận nhưng chưa xử lý)
- Bớt hẳn lớp "cache có thể lệch với nguồn thật" — đọc SQL Server luôn là dữ liệu mới nhất tại thời
  điểm feedback được ghi (mục 31), không còn khái niệm "cache chưa refresh kịp"
- Bớt luôn việc phải xây cơ chế rebuild cache từ SQL khi mất dữ liệu (gap đã từng nêu nhưng chưa giải
  quyết) — vì SQL Server VẪN LUÔN LÀ nơi đọc, không có bản sao nào có thể "mất"
- Caffeine cục bộ (per-instance) bị loại vì lý do cũ vẫn đúng: nhiều instance Material Matching Service
  sẽ thấy habit score/alias lệch nhau nếu cache không đồng bộ — bỏ cache hẳn tránh luôn vấn đề này,
  thay vì phải đổi sang một giải pháp cache phân tán khác
```

Điều kiện bắt buộc để phương án này chấp nhận được: 2 bảng `MaterialGoodsMappingMemory` và `MaterialAlias` phải có **index đúng theo pattern truy vấn** (mục 8.3/8.4) — nếu không có index, Bulk SELECT theo key sẽ suy biến thành table scan trên bảng ngày càng lớn, mất đúng lợi ích đã đánh đổi. Nếu sau này đo thực tế thấy latency Bulk SELECT này là bottleneck thật sự (không chỉ lo ngại lý thuyết), có thể thêm lại cache (Redis hoặc Caffeine) sau — interface repository (mục 22.2, `MappingMemoryRepository`/`MaterialAliasRepository`) đã tách sẵn nên đổi implementation không ảnh hưởng logic gọi.

Không cần cache thêm cho:

```text
Attribute/chi tiết MaterialGoods cho shortlist — đã lấy trực tiếp qua Bulk SELECT (mục 0.7/35), không
  cần duplicate vào Qdrant payload lẫn không cần cache riêng
Unit conversion — quy mô nhỏ, tính runtime rẻ, không đáng để thêm hạ tầng
```

---

## 28. Metrics đánh giá hệ thống

Không chỉ đo latency.

### Retrieval metrics

```text
Recall@1
Recall@3
Recall@5
Recall@10
MRR
NDCG@K
```

### Business metrics

> **Cập nhật (mục 19)**: vì Top-1 giờ luôn được auto-fill khi có candidate, "Auto-match rate" gần như luôn ~100% (mọi item có candidate đều được fill) và không còn phân biệt rõ với "Suggestion" như thiết kế trước — hai metric cũ **Auto-match rate** và **Suggestion acceptance rate** không còn nhiều ý nghĩa để tách riêng. Thay bằng các metric phản ánh đúng rủi ro mới (automation bias, mục 19):

```text
Precision@1 (tổng thể) — % Top-1 pre-fill đúng, tính trên MỌI item có candidate (không chỉ tập AUTO_MATCHED)
Precision@1 theo tier — tách riêng cho nhóm AUTO_MATCHED và nhóm SUGGESTED, để theo dõi threshold có
                         đang phân loại đúng "tin cậy cao" hay không
Override rate — % lần user đổi khỏi Top-1 đã pre-fill (theo tier AUTO_MATCHED/SUGGESTED riêng —
                 override rate cao ở nhóm AUTO_MATCHED là tín hiệu xấu, nghĩa là threshold quá lỏng)
Unmatched rate — % item không có candidate nào (mục 19) — càng thấp càng tốt, nhưng phải đi kèm
                 Precision@1 cao, không đánh đổi bằng cách hạ threshold để giảm Unmatched rate
Average candidates shown
Average user handling time per invoice
```

Ví dụ mục tiêu:

```text
Precision@1 tổng thể >= 95%
Precision@1 nhóm AUTO_MATCHED >= 99%
Override rate nhóm AUTO_MATCHED < 3%
Recall@5 >= 98%
Manual mapping giảm > 60%
```

Vì Top-1 luôn được auto-fill, **Precision@1 giờ quan trọng hơn cả** so với thiết kế trước — sai ở Top-1 không còn chỉ ảnh hưởng "gợi ý", mà ảnh hưởng trực tiếp tới giá trị đã điền sẵn trên UI (rủi ro automation bias, mục 19/33).

---

## 29. Logging phục vụ đánh giá

Mỗi request nên log:

```text
query
normalized query
retrievers used
candidate list
raw feature scores
final ranking
confidence
result status
user selection
processing time
```

Không nhất thiết đưa toàn bộ log vào application log file; có thể lưu analytical table riêng.

---

## 30. Cold Start Strategy

### User mới

```text
User history
    unavailable
        |
        v
Company + Partner history
        |
        v
Company history
        |
        v
Global / Pure Retrieval
```

### Company mới

```text
No company history
-> exact / lexical / semantic / attribute retrieval
```

Từ feedback đầu tiên bắt đầu build MappingMemory.

---

## 31. Mapping Memory Update

Sau khi user confirm:

```text
Raw query
-> normalize
-> query fingerprint
-> selected MaterialGoods
```

Update aggregate:

```text
frequency += 1
lastUsedDate = now
weightedFrequency recompute
confidence recompute
```

Không nhất thiết update matrix trực tiếp.

Interaction History là nguồn dữ liệu gốc.

MappingMemory là derived state/cache — nhưng "cache" ở đây nghĩa là **aggregate tính sẵn từ History** (đỡ phải tính lại mỗi lần), KHÔNG phải cache hạ tầng kiểu Redis: bảng này chính là nơi đọc trực tiếp lúc match (mục 0.7/27), ghi ngay tại bước này cũng chính là dữ liệu match-time đọc ở lần sau, không qua lớp trung gian nào.

---

## 32. Query Fingerprint

Fingerprint cần stable nhưng không quá mất thông tin.

Ví dụ:

```text
"XM HT PCB 40 - 50 KG"
"PCB40 XM HT 50kg"
```

Sau normalize có thể tạo token canonical order:

```text
50kg|ha|mang|pcb40|tien|xi
```

Tuy nhiên không nên dùng fingerprint này cho semantic representation.

Tách:

```text
lexicalFingerprint
semanticText
structuredAttributes
```

---

## 33. Không để Habit override Business Truth

Pipeline phải là:

```text
Retrieval
-> Candidate
-> Attribute Validation
-> Habit Reranking
```

Không phải:

```text
Habit cao
-> auto map ngay bất chấp attribute
```

Ví dụ user thường chọn D10 nhưng query hiện tại là D12 thì D10 không được boost vượt D12.

> **Quan trọng hơn kể từ khi đổi sang unconditional auto-fill (mục 19)**: trước đây nếu ranking sai (habit override attribute), hậu quả chỉ là Top-1 hiển thị sai trong danh sách gợi ý — user vẫn phải tự chọn nên có cơ hội phát hiện. Nay Top-1 **luôn được pre-fill tự động**, nên nếu nguyên tắc này bị vi phạm (attribute mismatch vẫn lọt lên Top-1 vì habit score cao), sai sót có thể lọt qua nếu user không review kỹ (xem rủi ro automation bias, mục 19). Vì vậy Attribute Validation (mục 14) phải chạy **trước và độc lập** với Habit Reranking, không có ngoại lệ, đặc biệt với `HARD_ATTRIBUTE` (mục 14).

---

## 34. Retrieval Router

Có thể chọn strategy động theo query.

### Query ngắn

```text
"D10"
```

Ưu tiên:

```text
attribute
lexical
habit
```

### Query dài

```text
"Nước uống đóng chai Lavie dung tích 500ml"
```

Ưu tiên:

```text
semantic
attribute
lexical
```

### Query có memory confidence rất cao

```text
history confidence >= threshold
```

Có thể skip semantic retrieval để giảm cost.

---

## 35. Performance Strategy

### Batch embedding

Không embed từng dòng riêng nếu provider hỗ trợ batch. BGE-M3 Embedding Service (mục 6/7) nên expose endpoint batch (`POST /embed` nhận mảng text) — `FlagEmbedding` hỗ trợ encode batch native, tận dụng để giảm số lần round-trip HTTP giữa Material Matching Service và Embedding Service khi xử lý nhiều item cùng lúc (mục 20/21).

### Batch Qdrant search

Gửi nhiều query vector trong một request nếu SDK/API hỗ trợ.

### Bulk resolve attribute — SQL Server cho shortlist, KHÔNG cho toàn catalog

> **Cập nhật (mục 0.7 nới phạm vi)**: khác với thiết kế trước (loại bỏ hoàn toàn `SELECT ... WHERE ID IN (...)`), nay bước này được khôi phục lại — nhưng chỉ chạy **sau Candidate Union** (mục 13), trên shortlist đã thu hẹp (Top 20-50/item), không phải toàn bộ catalog.

```text
SAI (N+1, đúng cái mục 20 luôn cảnh báo):
  for mỗi item: SELECT ... WHERE ID = candidate.id

ĐÚNG:
  gom TOÀN BỘ candidate ID của CẢ BATCH (nhiều invoice, nhiều item) thành 1 danh sách
  -> 1 lần SELECT ... WHERE ID IN (@id1, @id2, ..., @idN)
  -> map kết quả về lại từng candidate trong bộ nhớ
```

Payload Qdrant (mục 9, đã gọn lại) chỉ cần đủ cho retrieval/filter — không cần ôm hết attribute nữa, vì bước bulk-resolve này lấp đúng phần còn thiếu (unit, category, attribute kỹ thuật) mà không vi phạm nguyên tắc tránh N+1, do luôn gộp theo batch chứ không lặp theo item.

### Parallel retrieval

Các retriever độc lập có thể chạy parallel:

```text
history
lexical
semantic
```

Nhưng phải giới hạn thread pool để tránh overload.

### Batch cross-encoder reranking — giới hạn shortlist chặt

Cross-encoder (mục 15.1) là bước **đắt nhất** trong toàn pipeline vì không precompute được — chi phí tỷ lệ thuận với `số item x số candidate mỗi item`. Bắt buộc:

```text
- Chỉ chạy trên shortlist đã qua Attribute Validation (mục 14), KHÔNG chạy trên toàn bộ Candidate Union
- Giới hạn cứng số candidate mỗi item đưa vào cross-encoder (Top 20-50, khớp giới hạn Semantic Retriever mục 12.6)
- Gộp nhiều cặp (query, candidate) của CẢ BATCH hóa đơn thành 1 request /rerank (mục 20/21),
  không gọi tuần tự từng item — cùng nguyên tắc tránh N+1 đã áp dụng cho embedding/Qdrant
- Nếu 1 batch quá lớn (nhiều nghìn cặp), chia thành nhiều sub-batch theo giới hạn của
  Cross-Encoder Reranker Service (mục 6), không gửi 1 request khổng lồ duy nhất
```

---

## 36. Failure Handling

> **Cập nhật theo mục 0.7**: vì Exact/Lexical/Fuzzy (mục 12.2-12.5) giờ chạy trên payload Qdrant chứ không phải SQL Server trực tiếp, các retriever này **không còn là fallback độc lập** khi Qdrant sập — khác với bản đề xuất gốc.

### Material Matching Service unavailable (gRPC timeout/connection refused)

> **Thêm mới theo mục 0.6/6**: vì Matching Engine giờ là service riêng, dbtservice gọi qua **gRPC** (mục 23) — đây là một điểm lỗi mới không tồn tại khi module còn nằm in-process.

```text
gRPC call timeout/error --> coi như "rẽ nhánh" thất bại, KHÔNG throw lỗi lên toàn bộ findAllMaterialGoodsMap
--> item đó trả UNMATCHED, các item đã match bởi exact-match (SQL, trong dbtservice) vẫn trả về bình thường
```

Nên dùng timeout ngắn (vài trăm ms) + không retry vô hạn, để không kéo chậm cả response `findAllMaterialGoodsMap` khi Material Matching Service down hoặc chậm. Cân nhắc circuit breaker (ví dụ Resilience4j) ở `MaterialGoodsMatchingGrpcClient` (mục 22.1) để tránh gọi lặp lại liên tục khi service đang down.

### Qdrant unavailable

> **Cập nhật quan trọng (mục 0.6) — rủi ro tăng so với bản trước**: trước đây khi Qdrant sập, `findAllMaterialGoodsMap` (SQL exact-match) vẫn chạy như một "lưới an toàn" phía sau, nên chỉ các item chưa exact-match mới bị ảnh hưởng. **Lưới an toàn đó không còn tồn tại** — exact-match SQL đã bị bỏ hẳn (mục 0.6 điểm 1). Vì vậy khi Qdrant (hoặc Material Matching Service nói chung) down, **toàn bộ item của request, không phân biệt**, đều trả `UNMATCHED` — kể cả các case trước đây exact-match SQL từng xử lý được ngay lập tức. Đây là một đánh đổi có chủ đích của quyết định "bỏ exact-match SQL, dùng thẳng Matching Service cho mọi item" — cần ghi nhận rõ với business trước khi triển khai, vì nó làm tăng blast radius của một lần Qdrant/Matching Service outage so với kiến trúc trước.

Toàn bộ retriever bên trong Material Matching Service (Historical/Exact/Lexical/Fuzzy/Semantic) đều phụ thuộc Qdrant → coi như Material Matching Service tạm thời không khả dụng cho **mọi item**. Từ góc nhìn dbtservice, việc này biểu hiện giống hệt case "gRPC unavailable" ở trên (response rỗng/lỗi/timeout) — dbtservice không cần phân biệt nguyên nhân, chỉ cần fallback UNMATCHED như mô tả trên.

Fallback thực tế còn lại:

```text
Historical (Mapping Memory, đọc trực tiếp SQL Server) — vẫn dùng được vì không phụ thuộc Qdrant
                            (nếu Material Matching Service còn sống nhưng riêng Qdrant sập — service
                            có thể tự fallback nội bộ về Historical/Memory only, KHÔNG cần dbtservice
                            biết chi tiết) — miễn SQL Server vẫn sống; nếu CẢ Qdrant lẫn SQL Server
                            cùng sập thì mới thực sự không còn fallback nào (xem "SQL Server
                            unavailable" bên dưới — khác biệt lớn so với thiết kế có Redis trước đây)
Nếu chính Material Matching Service không gọi được (gRPC down) --> mọi item trả UNMATCHED,
                            không fail cả request findAllMaterialGoodsMap (mục 42, nguyên tắc 18)
```

Không nên làm hỏng toàn bộ nghiệp vụ hóa đơn — invoice vẫn phải trả về được (không throw lỗi), chỉ khác là **không còn item nào được auto-match/suggest** trong lúc outage, thay vì trước đây vẫn còn phần exact-match SQL chạy được.

### BGE-M3 Embedding Service unavailable

> **Cập nhật quan trọng (mục 6/7/9)**: khác với giả định trước đây ("chỉ ảnh hưởng Semantic Retriever"), vì quyết định dùng BGE-M3 sinh **cả dense lẫn sparse trong cùng 1 lần gọi model** (mục 9/12.5), khi BGE-M3 Embedding Service down thì Material Matching Service **không lấy được vector nào cho query mới** (cả dense lẫn sparse) — ảnh hưởng rộng hơn so với thiết kế BM25-tự-tính trước đó.

Ảnh hưởng cụ thể khi BGE-M3 Embedding Service down:

```text
Semantic Retriever (mục 12.6)     -- KHÔNG chạy được (cần dense vector của query)
BM25-like / sparse (mục 12.5)     -- KHÔNG chạy được (sparse vector của query cũng từ BGE-M3)
Historical/Memory (mục 12.1)      -- vẫn chạy bình thường (đọc trực tiếp SQL Server
                                      MaterialGoodsMappingMemory, không cần embedding)
Exact Retriever (mục 12.2)        -- vẫn chạy được NẾU implement bằng Qdrant payload filter thuần
                                      (so khớp field normalizedName, không phải vector query)
Token-set/Fuzzy (mục 12.3-12.4)   -- suy giảm: cần một candidate set ban đầu để tính Jaccard/fuzzy
                                      trong bộ nhớ; nếu không còn vector search để lấy candidate set,
                                      chỉ còn dựa vào candidate set từ Exact Retriever (payload filter)
                                      — recall thấp hơn hẳn so với bình thường, nhưng vẫn còn hoạt động
                                      một phần thay vì tắt hẳn
```

Vì cả dense lẫn sparse cùng phụ thuộc 1 điểm lỗi (BGE-M3 Embedding Service), nên **coi outage này tương đương với Qdrant unavailable** ở mục trên về mặt hệ quả cho status: Material Matching Service nên fallback status `UNMATCHED` cho các item không còn đủ candidate chất lượng, thay vì cố gắng suy luận sai qua candidate set nghèo nàn — nhất quán với nguyên tắc "precision hơn recall" (mục 42, nguyên tắc 9) và tránh rủi ro auto-fill Top-1 sai (mục 19/33) từ một candidate set không đáng tin cậy trong lúc outage.

### Cross-Encoder Reranker Service unavailable (MỚI)

> Khác hẳn với BGE-M3 Embedding Service unavailable ở trên — cross-encoder (mục 15.1) là một **tầng bổ sung/tăng cường** cho FinalScore (mục 17), không phải điều kiện tiên quyết để có candidate. Nếu Cross-Encoder Reranker Service down, Material Matching Service **vẫn hoạt động bình thường**, chỉ giảm chất lượng rerank:

```text
crossEncoderScore = null/0 cho toàn bộ candidate trong request đó (không throw lỗi, không retry chặn luồng)
FinalScore (mục 17) tính lại theo trọng số CÒN LẠI (semantic/lexical/attribute/habit), bỏ qua term
  crossEncoderScore — tương đương công thức V1 gốc trước khi thêm cross-encoder
Status/confidence vẫn theo mục 19 bình thường, chỉ dựa trên feature còn lại — KHÔNG hạ toàn bộ về
  UNMATCHED như case BGE-M3/Qdrant down (vì candidate vẫn có, chỉ thiếu 1 tín hiệu rerank)
```

Nên set timeout ngắn + circuit breaker cho lời gọi Cross-Encoder Reranker Service tương tự khuyến nghị ở mục "Material Matching Service unavailable" phía trên, để tránh outage của tầng bổ sung này kéo chậm cả response chính.

### SQL Server unavailable

> **Cập nhật (mục 0.6)**: `findAllMaterialGoodsMap` không còn tự query SQL Server nữa, nên SQL Server của dbtservice bị down **không còn ảnh hưởng gì tới luồng match** (chỉ ảnh hưởng nghiệp vụ GDT khác của dbtservice, ngoài phạm vi tài liệu này).

Ảnh hưởng thực sự chỉ còn ở phía Material Matching Service — và **sau khi bỏ Redis (mục 27), phạm vi ảnh hưởng rộng hơn bản trước**: ghi feedback (mục 24), Outbox worker (mục 25), Bulk SELECT attribute cho shortlist (mục 14/35), VÀ giờ thêm cả **Historical/Mapping Memory Retriever + Alias expansion** (mục 12.1/8.4/27 — trước đây đọc Redis nên sống sót qua outage này, nay đọc thẳng SQL Server nên KHÔNG còn sống sót được) — tất cả đều fail nếu SQL Server (datasource riêng của Material Matching Service) down.

- **Historical/Mapping Memory Retriever** (mục 12.1) và **Alias expansion** (mục 8.4/11) sẽ fail — đây là khác biệt lớn nhất so với thiết kế có Redis: trước đây 2 nguồn này sống sót qua SQL Server outage (đọc cache), nay phụ thuộc trực tiếp SQL Server. Khuyến nghị: bỏ qua bước Alias expansion (query đi tiếp không alias, giảm recall nhưng không fail cứng) và coi Historical/habit score là thiếu (0), không chặn các retriever còn lại.
- **Exact/Lexical/Fuzzy/Semantic Retriever** (mục 12.2-12.6, đọc Qdrant) **vẫn hoạt động bình thường** — không đổi, đúng mục 0.7 (retrieval toàn catalog không phụ thuộc SQL Server).
- **Bulk SELECT attribute cho shortlist** sẽ fail — cần fallback rõ ràng: nếu không lấy được attribute chi tiết, Attribute Validation (mục 14) không thể chạy HARD_ATTRIBUTE check đầy đủ. Khuyến nghị: **coi như chưa qua được Attribute Validation → hạ status xuống `SUGGESTED` thay vì `AUTO_MATCHED`** (không tự tin auto-fill khi chưa kiểm tra được attribute), thay vì fail cứng cả item hoặc bỏ qua luôn bước validate (rủi ro attribute mismatch lọt qua, mục 33).
- Request nên fail/degrade theo chính sách hệ thống chỉ cho phần phụ thuộc SQL Server (ghi feedback, Historical/Alias, bulk-resolve attribute) — Exact/Lexical/Fuzzy/Semantic vẫn chạy được qua Qdrant nên item vẫn có thể ra `SUGGESTED` (không nhất thiết `UNMATCHED` toàn bộ) trong lúc SQL Server outage, miễn Qdrant còn sống. Chỉ khi CẢ Qdrant lẫn SQL Server cùng down mới thực sự không còn candidate nào (`UNMATCHED` toàn bộ).

---

## 37. Security / Multi-tenant

Nếu hệ thống nhiều company:

Qdrant payload phải có:

```text
companyId
```

Vector query phải filter đúng tenant nếu MaterialGoods theo từng company.

Không để candidate của company A xuất hiện cho company B.

MappingMemory cũng luôn scope theo CompanyID.

---

## 38. Roadmap triển khai

### Phase 0 - Data instrumentation + khởi tạo Material Matching Service

Mục tiêu: bắt đầu thu dữ liệu ngay, đồng thời dựng khung service mới (mục 0.6/6/22) — vì mọi phase sau đều chạy trong service này, không còn trong dbtservice.

Thực hiện:

```text
Material Matching Service — project mới, skeleton Spring Boot + gRPC server (rỗng, chỉ trả UNMATCHED)
gRPC client trong dbtservice (MaterialGoodsMatchingGrpcClient, mục 22.1) — gọi cho MỌI item, luôn
findAllMaterialGoodsMap bỏ hẳn exact-match SQL cũ, chỉ còn forward toàn bộ description (mục 0.6/23)
MappingHistory table (trong DB của Material Matching Service, datasource riêng — mục 22.2)
Feedback API (endpoint vẫn ở dbtservice, forward qua gRPC sang Material Matching Service — mục 24)
Log selected candidate
Log candidate list (toàn bộ item, không chỉ case trước đây "rơi vào nhánh rỗng")
```

Ngay cả khi Material Matching Service ở Phase 0 chỉ là skeleton trả UNMATCHED cho mọi item (chưa có retrieval/ranking thật), vẫn nên bắt đầu log ngay từ ngày đầu — vì từ Phase 0 trở đi, **toàn bộ item** (không riêng case trước đây "chưa match") đều đi qua service này, nên tập dữ liệu log cũng cần bao phủ toàn bộ, làm nền cho Phase 1 trở đi.

---

### Phase 1 - Query normalization + lexical matching

Thực hiện:

```text
Normalizer
Alias dictionary
Unit normalization
Token-set similarity
Fuzzy similarity
Exact normalized match
```

Mục tiêu:

- giải quyết alias.
- giải quyết đảo thứ tự từ.
- giải quyết typo đơn giản.

---

### Phase 2 - Semantic Retrieval

Thêm:

```text
EmbeddingProvider
Qdrant
Vector indexing
Outbox sync
Batch semantic search
```

Mục tiêu:

- xử lý tên khác nhau nhưng cùng nghĩa.

---

### Phase 3 - Mapping Memory

Thêm:

```text
Company + Partner + Query memory
User memory
frequency
recency
confidence
```

Mục tiêu:

- giảm semantic calls.
- tận dụng lịch sử.
- giải quyết cold start theo tầng.

---

### Phase 4 - Hybrid Ranking

Kết hợp:

```text
semantic
cross-encoder rerank (MỚI — AITeamVN/Vietnamese_Reranker, mục 15.1, chạy trên shortlist sau attribute)
lexical
token set
attribute
habit
```

Dùng weighted scoring + threshold (mục 17 — công thức FinalScore đã cập nhật với `crossEncoderScore`).

---

### Phase 5 - Attribute Extraction nâng cao

Xây rule/regex/parser cho:

```text
size
weight
volume
diameter
model
brand
spec
```

Mục tiêu:

- tránh false positive giữa các mặt hàng gần giống.

---

### Phase 6 - Learning to Rank

Khi có đủ feedback history:

```text
train ranking model
validate offline
A/B test
```

Model không thay thế retrieval; chỉ thay reranker.

---

## 39. MVP khuyến nghị

Toàn bộ danh sách dưới đây triển khai trong **Material Matching Service** — service riêng, tách khỏi cả dbtservice lẫn BE `ebweb200` (mục 0.6, mục 6). dbtservice chỉ giữ phần gRPC client mỏng (mục 22.1). Nếu cần làm bản đầu khả thi nhanh:

```text
SQL Server
Spring Boot
Qdrant
BGE-M3 Embedding Service (local, Python + FlagEmbedding — mục 7)
Cross-Encoder Reranker Service (local, AITeamVN/Vietnamese_Reranker — mục 7/15.1)
Normalizer
Alias dictionary
Token-set similarity
Semantic search
MappingHistory
MappingMemory
Weighted reranking (bao gồm crossEncoderScore, mục 17)
Outbox sync
```

Chưa cần:

```text
Elasticsearch
Kafka
separate microservice
GPU infrastructure
Learning-to-Rank
complex recommender
```

---

## 40. Phiên bản Architecture MVP

```text
                        Angular
                           |
                           v
                BE (ebweb200) — proxy passthrough, không đổi
                           |
                           v
                       dbtservice
                           |
              +------------+-------------+
              |                          |
              v                          v
          SQL Server                  gRPC (MỌI item, không điều kiện)
      (datasource riêng                 |
       dbtservice, cho nghiệp vụ         v
       GDT khác — KHÔNG dùng      Material Matching Service (MỚI, service riêng)
       cho match nữa, mục 0.6)           |
                          +---------------+
                          |               |
                          v               v
                      SQL Server        Qdrant
                  (datasource riêng   (match-time —
                   của service này)    retrieval toàn catalog)
                          |               |
                  MappingHistory (mới) Vector Index
                  MappingMemory (mới)  + payload gọn
                  Alias (mới) — đọc
                    trực tiếp theo key
                  Outbox (mới)
                          ^
                          | Mapping Memory/Alias: đọc/ghi ĐỒNG BỘ theo key, gộp batch (mục 0.7/27)
                          | Bulk SELECT shortlist: ĐỒNG BỘ, gộp batch (mục 0.7/35)
                          | Outbox -> Qdrant: BẤT ĐỒNG BỘ (mục 25)
```

Inside dbtservice:

```text
SyncInvoiceServiceImpl.findAllMaterialGoodsMap (endpoint/signature giữ nguyên; KHÔNG còn exact-match
SQL — chỉ đọc description rồi forward toàn bộ, mục 0.6/23)
   |
   v
MaterialGoodsMatchingGrpcClient (mục 22.1) --gRPC--> Material Matching Service (cho MỌI item, luôn)
```

Inside Material Matching Service:

```text
MaterialMatchingGrpcService (nhận request gRPC, mục 22.2/23) --> QueryProcessor
                   |
                   +---- MappingMemory/Alias (Bulk SELECT SQL Server theo key, gộp batch — mục 0.7/27)
                   +---- Exact/Fuzzy/Token (đọc Qdrant payload, KHÔNG đọc SQL full-text index)
                   +---- Embedding -> Qdrant (dense + sparse)
                   |
                   v
              Candidate Union
                   |
                   v
              Bulk SELECT SQL Server WHERE ID IN (...) (gộp batch, MỚI — mục 0.7/35)
                   |
                   v
              Attribute Validator (dùng data vừa Bulk SELECT — mục 14)
                   |
                   v
              Cross-Encoder Reranker (MỚI — gọi Vietnamese_Reranker Service, chỉ shortlist Top 20-50,
                   mục 15.1) — kết quả crossEncoderScore đưa vào Feature Vector bên dưới
                   |
                   v
              Weighted Reranker
                   |
                   v
              Confidence
                   |
                   +---- AUTO
                   +---- SUGGEST
                   +---- UNMATCHED
                   |
                   v
              trả response gRPC về dbtservice --> merge vào response REST hiện có --> BE proxy --> FE
                   |
                   v (khi user chọn, FE gọi lại endpoint feedback ở dbtservice như mục 24)
              SubmitFeedback (gRPC, mục 23) --> ghi SQL Server (datasource riêng) — cập nhật
              MappingHistory + MappingMemory trực tiếp (mục 31), không còn bước "refresh cache" riêng
```

---

## 41. Tách thành service riêng — đã thực hiện ngay từ đầu (không đợi)

> **Cập nhật quan trọng**: mục này ban đầu là phân tích "khi nào NÊN tách" (coi tách là một bước tối ưu hoá sau này, sau khi đã triển khai module bên trong dbtservice). Quyết định hiện tại (mục 0.6, mục 6) đã **tách Material Matching Service thành service riêng ngay từ Phase 0**, không đợi các điều kiện liệt kê bên dưới xảy ra. Lý do đổi: tách sẵn từ đầu tránh việc phải rewrite interface/đóng gói lại thành service sau này, và giữ dbtservice gọn cho đúng một nhiệm vụ (đồng bộ hóa đơn GDT) thay vì gánh thêm một domain khác biệt (matching/ranking/vector search) trong cùng JVM/deploy unit. Phần phân tích gốc dưới đây giữ lại vì vẫn còn giá trị tham khảo cho câu hỏi kế tiếp: **khi nào tách xa hơn nữa** (ví dụ tách riêng Embedding Worker khỏi chính Material Matching Service).

Các lý do gốc từng liệt kê để cân nhắc tách (nay đã áp dụng ngay từ đầu, không phải chờ):

- nhiều backend/module khác ngoài dbtservice/ebweb200 cần gọi chung.
- embedding/vector workload lớn tới mức ảnh hưởng tới luồng đồng bộ thuế chính của dbtservice.
- cần scale riêng matching engine.
- muốn deploy model độc lập.
- cần release cycle khác nhịp đồng bộ thuế.

Pattern giao tiếp đã chọn — **gRPC + `.proto`**, theo đúng tiền lệ tách entity đã có trong dbtservice (`PPBillTax`/`SABillTax` — `.proto` + `@GrpcClient("dbtservice")` gọi từ BE, xem `PPBillTaxGrpcClientImpl`/`SABillTaxGrpcClientImpl` trong BE), áp dụng cho chiều **dbtservice -> Material Matching Service** (mục 22, mục 23) — khác với chiều BE -> dbtservice của tiền lệ gốc, nhưng cùng cơ chế kỹ thuật:

```text
dbtservice
       |  gRPC (theo pattern PPBillTaxGrpcService hiện có)
       v
Material Matching Service (service riêng, mục 6)
       |
       +---- SQL Server (datasource riêng)
       +---- Qdrant
```

Câu hỏi còn mở: có nên tách tiếp **Embedding Worker** ra khỏi Material Matching Service thành service thứ tư hay không, khi tải embedding/vector lớn tới mức ảnh hưởng riêng tới latency match-time của chính Material Matching Service. Áp dụng đúng pattern gRPC tương tự nếu cần. Thiết kế interface sạch từ đầu (mục 23) để việc extract sau này không cần rewrite logic.

---

## 42. Các nguyên tắc kiến trúc quan trọng

1. SQL Server luôn là source of truth.
2. Qdrant chỉ là search index.
3. Không dùng vector score đơn lẻ để auto-map.
4. Habit chỉ là feature, không phải truth.
5. Critical attribute có quyền reject candidate.
6. Feedback phải được lưu từ version đầu.
7. MappingMemory là derived state; History mới là dữ liệu gốc.
8. Xử lý theo batch, tránh N+1.
9. **Cập nhật (mục 19)**: Top-1 giờ luôn được auto-fill khi có candidate (không còn threshold gate việc fill) — nên "precision hơn recall" giờ áp dụng cho **chất lượng ranking Top-1 nói chung** (Precision@1, mọi item), không chỉ cho tập con "đủ tin cậy" như thiết kế trước. Confidence threshold (mục 19) chỉ còn quyết định status AUTO_MATCHED/SUGGESTED để cảnh báo UI, không quyết định recall của việc auto-map nữa.
10. Retrieval và ranking là hai bước khác nhau.
11. **Cập nhật (mục 0.6/36)**: không còn fallback SQL exact-match khi Qdrant/Material Matching Service unavailable như thiết kế trước — khi outage, toàn bộ item trả `UNMATCHED` (đánh đổi có chủ đích, xem mục 36). Vẫn phải đảm bảo request không bị fail/throw lỗi, chỉ khác là không còn item nào được auto-match/suggest trong lúc outage.
12. Có full reindex strategy từ SQL Server.
13. Multi-tenant filter phải được áp dụng ở mọi tầng.
14. Tách abstraction embedding/vector để có thể thay công nghệ về sau.
15. **Cập nhật (mục 0.6)**: `findAllMaterialGoodsMap` giữ nguyên **signature/endpoint** (để BE/FE không đổi gì), nhưng không còn giữ logic exact-match SQL bên trong — thân hàm nay chỉ forward toàn bộ item sang Material Matching Service (qua gRPC), không còn nhánh điều kiện "gọi khi rỗng".
16. Module mới là **service riêng** (Material Matching Service), tách khỏi cả dbtservice lẫn BE ngay từ đầu, giao tiếp với dbtservice qua gRPC — dbtservice chỉ giữ vai trò orchestrator mỏng (forward mọi item, không điều kiện), và vẫn là nơi FE/BE tiếp tục gọi vào như cũ qua proxy có sẵn của BE (mục 0.3, mục 0.6, mục 6).
17. **Cập nhật (mục 0.7/27 — bỏ Redis)**: ràng buộc thật sự là *không quét toàn bộ catalog MaterialGoods bằng SQL Server* — Exact/Lexical/Fuzzy/Semantic (mục 12.2-12.6) luôn đọc Qdrant payload (đã gọn, chỉ đủ cho retrieval/filter, mục 9), không bao giờ query SQL. Historical/Mapping Memory và Alias (mục 12.1/8.4) thì khác — đây là tra cứu theo key có index, không phải quét catalog, nên đọc **trực tiếp SQL Server** (Bulk SELECT gộp batch, mục 27), không cần Redis hay bất kỳ cache nào. Sau khi có shortlist nhỏ (Candidate Union, mục 13), cũng **được phép Bulk SELECT SQL Server gộp theo batch** để lấy attribute/chi tiết đầy đủ (mục 14/35). Tóm lại: cấm quét catalog bằng SQL, không cấm SQL nói chung — mọi truy vấn SQL trong pipeline (Mapping Memory/Alias, bulk-resolve shortlist, ghi feedback/Outbox) đều là tra cứu theo key hoặc ghi, luôn gộp batch, không bao giờ N+1.
18. Giao tiếp dbtservice <-> Material Matching Service phải có timeout ngắn + fallback UNMATCHED khi lỗi/timeout — không được làm chậm hay làm fail luồng `findAllMaterialGoodsMap` chính khi Material Matching Service down (mục 36).
19. **Mới**: Cross-Encoder Reranker (mục 15.1) là tầng **bổ sung/tăng cường**, không phải điều kiện tiên quyết — nếu service này down, hệ thống vẫn hoạt động (rerank theo các feature còn lại, mục 36), KHÔNG hạ toàn bộ về UNMATCHED như khi BGE-M3/Qdrant down. Đồng thời `crossEncoderScore`, dù là tín hiệu chính xác nhất, KHÔNG được phép override quyền phủ quyết của Attribute Validation với `HARD_ATTRIBUTE` (mục 14/33) — chỉ là một feature trong FinalScore, không phải luật tuyệt đối.

---

## 43. Thuật toán tổng hợp đề xuất

### Query Understanding

```text
Normalization
Alias Expansion
Unit Normalization
Tokenization
Regex / Rule-based Attribute Extraction
```

### Lexical Retrieval

```text
Exact normalized match
Jaccard token similarity
Trigram similarity
Normalized Levenshtein
BM25 nếu có search engine
```

### Semantic Retrieval

```text
Dense Embedding
Cosine similarity / distance
Approximate Nearest Neighbor search qua Qdrant
```

### Neural Reranking (MỚI)

```text
Cross-Encoder (AITeamVN/Vietnamese_Reranker, mục 15.1)
Chạy trên shortlist Top 20-50 sau Attribute Validation, KHÔNG chạy toàn bộ catalog
Tín hiệu chính xác nhất trong feature vector — trọng số cao trong FinalScore (mục 17)
```

### Habit

```text
Frequency
Consistency ratio
Recency decay
Contextual mapping memory
User / Company / Partner hierarchy
```

### Ranking

Version 1:

```text
Weighted linear scoring
```

Version 2:

```text
LambdaMART / LightGBM Ranker / XGBoost ranking
```

### Confidence

```text
Top1 final score
Top1 vs Top2 margin
Critical attribute validation
Historical consistency
```

---

## 44. Định hướng dài hạn

Khi dữ liệu mapping đủ lớn, hệ thống có thể tiến tới:

```text
Personalized Search
Contextual Learning-to-Rank
Automatic alias discovery
Active Learning
Query clustering
Supplier-specific vocabularies
Material attribute ontology
```

Ví dụ hệ thống tự phát hiện:

```text
"XM HT"
"Xi mang HT"
"XM Ha Tien"
```

thường cùng map vào một item và đề xuất alias mới.

Có thể yêu cầu admin approve alias trước khi áp dụng global.

---

## 45. Kết luận

Giải pháp phù hợp nhất cho bài toán hiện tại là một **Hybrid Material Goods Matching Engine** gồm ba nguồn tín hiệu lớn:

```text
1. Retrieval
   - exact
   - lexical
   - fuzzy
   - token-set
   - semantic vector (BGE-M3)
   - structured attributes

2. Neural Reranking (MỚI — mục 15.1)
   - cross-encoder (AITeamVN/Vietnamese_Reranker) trên shortlist sau Attribute Validation
   - tín hiệu chính xác nhất, không precompute được nên chỉ áp dụng shortlist nhỏ

3. Habit / Feedback
   - user history
   - company history
   - partner-specific history
   - frequency
   - recency
   - consistency
```

Ba nguồn không hoạt động độc lập mà hợp nhất tại tầng reranking:

```text
Tax Item
   |
   v
Query Understanding
   |
   v
Candidate Retrieval
   |
   v
Attribute Validation
   |
   v
Cross-Encoder Reranking (MỚI — mục 15.1)
   |
   v
Personalized Reranking
   |
   v
Confidence
   |
   +---- Auto Match
   +---- Suggest Top-K
   +---- Unmatched
   |
   v
User Feedback
   |
   v
Mapping History / Memory
```

Đối với stack hiện tại, cấu hình hợp lý cho MVP là:

```text
Spring Boot 2.5.5 / Java 11 — cho CẢ dbtservice (gRPC client mỏng) và Material Matching Service (mới)
SQL Server (EASYBOOKS134/EASYBOOKS — cùng DB BE đang dùng, datasource riêng cho Material Matching Service)
gRPC + Protobuf (hợp đồng dbtservice <-> Material Matching Service, mục 22/23)
Qdrant
BGE-M3 Embedding Service (local, self-hosted — Python + FlagEmbedding, dense+sparse 1 lần gọi, mục 7)
Cross-Encoder Reranker Service (local, self-hosted — AITeamVN/Vietnamese_Reranker, mục 7/15.1 —
                                 có thể host chung Python process với BGE-M3 Embedding Service)
Outbox Pattern (mới với BE cho phần ghi MaterialGoods — mục 25)
Mapping History
Mapping Memory
Hybrid Retrieval
Weighted Reranking (bao gồm crossEncoderScore, mục 17)
```

**Quyết định đã chốt (mục 0.6, cập nhật)**: thiết kế dưới dạng **service riêng, mới hoàn toàn** — **Material Matching Service** — tách khỏi CẢ dbtservice lẫn BE `ebweb200` **ngay từ Phase 0**, không đợi tới khi có nhu cầu mở rộng mới tách như cân nhắc ban đầu. `findAllMaterialGoodsMap` giữ nguyên **signature/endpoint** nhưng **không còn tự chạy exact-match SQL nữa** — thân hàm chỉ forward **toàn bộ item, không điều kiện** sang Material Matching Service qua một gRPC client mỏng; exact match giờ là một retrieval signal bên trong Material Matching Service (Exact Retriever, mục 12.2, chạy trên Qdrant). SQL Server đổi vai trò hoàn toàn: không còn được đọc đồng bộ ở bất kỳ điểm nào trong luồng match (kể cả điểm exact-match cũ) — chỉ còn là **data nguồn/source of truth nạp vào Qdrant qua Outbox** (mục 0.7, mục 25) và nơi ghi feedback trực tiếp (mục 24). BE `ebweb200` không cần đổi gì, FE tiếp tục gọi qua cùng endpoint như hiện tại (mục 0.3). Giao tiếp dbtservice -> Material Matching Service dùng gRPC, tái dùng đúng pattern đã có tiền lệ trong dbtservice (`PPBillTax`/`SABillTax`, xem mục 41). Đánh đổi chấp nhận: khi Material Matching Service/Qdrant outage, toàn bộ item (không chỉ phần trước đây "chưa match") tạm thời trả `UNMATCHED` — không còn lưới an toàn SQL exact-match phía sau (mục 36).
