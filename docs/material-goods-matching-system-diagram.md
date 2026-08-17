# Sơ đồ hệ thống — Material Goods Matching Engine

> Vẽ lại trực quan từ `material-goods-matching-plan.md` (kiến trúc, mục 0.6/6/7/9) và `material-goods-matching-implementation-plan.md` (lộ trình triển khai). Mermaid — xem trực tiếp trong VS Code (Markdown Preview) hoặc GitHub.

---

## 1. Sơ đồ hệ thống tổng thể (deployment/service architecture)

> **Đã tinh gọn** — chỉ giữ cấp **service**, bỏ hết tên class nội bộ (PriorityController, TaxSyncService, SyncInvoiceServiceImpl...) vì đó là phần gây rối mắt nhất, không cần thiết ở sơ đồ hệ thống. Muốn xem cấp class, đọc mục 6/22 của `material-goods-matching-plan.md`.

```mermaid
flowchart TB
    FE["Angular / Client"] --> BE["BE ebweb200<br/>(Luồng 2/3 giữ nguyên; Luồng 1 CẦN SỬA — mục 0.3/0.6)"]
    BE -->|"Luồng 1: POST find-material-goods-by-names<br/>(MỚI — Tạo chứng từ, mục 0.6 điểm 6)"| DBT["dbtservice<br/>(orchestrator mỏng — mục 0.6)"]
    BE -->|"Luồng 2: POST find-material-goods-map<br/>(đã có — Kết quả xử lý hóa đơn, mục 0.2a)"| DBT
    DBT <-->|"gRPC: Match / SubmitFeedback"| MMS["Material Matching Service<br/>(service riêng — mục 6)"]

    MMS -->|"đọc match-time (retrieval toàn catalog)"| QD[("Qdrant")]
    MMS -->|"embed / rerank"| ML["Python ML Service<br/>BGE-M3 + Vietnamese_Reranker"]
    MMS -->|"Bulk SELECT: Mapping Memory/Alias theo key + shortlist attribute (mục 0.7/27/35) + ghi feedback"| SQL[("SQL Server")]

    BE -.->|"INSERT OutboxEvent (async)"| SQL
    SQL -.->|"Outbox Worker đọc PENDING (async)"| MMS
    MMS -.->|"upsert sau khi embed"| QD
```

**Đọc sơ đồ**:

- **Đường nét liền** = luồng match-time (đồng bộ, ảnh hưởng latency response cho FE) — **4 service** nối tiếp nhau (FE → BE → dbtservice → Material Matching Service) rồi tỏa ra 4 hạ tầng. BE → dbtservice giờ có **2 đường riêng biệt** (Luồng 1 mới, Luồng 2 đã có) — chi tiết từng luồng xem mục 1.1 ngay bên dưới.
- **Đường nét đứt** = luồng Outbox (bất đồng bộ, không ảnh hưởng latency match — mục 0.7/25) — cố tình tách hẳn khỏi luồng chính để không rối với nhau.
- **Đính chính (mục 0.3)**: bản trước ghi "BE không đổi" cho toàn bộ luồng match — chỉ đúng cho Luồng 2/3. **Luồng 1 ("Tạo chứng từ") cần sửa BE thật sự** (đổi từ query cục bộ sang proxy sang dbtservice) — đây là phát hiện quan trọng nhất của đợt rà soát gần nhất, xem mục 1.1.
- **Cập nhật (mục 0.7 nới phạm vi)**: `MMS → SQL` giờ có 3 lý do — retrieval **toàn catalog** (Exact/Lexical/Fuzzy/Semantic) vẫn KHÔNG đụng SQL (chỉ Qdrant); nhưng Historical/Mapping Memory + Alias (tra cứu theo key, không phải quét catalog) VÀ bước bulk-resolve attribute sau khi thu hẹp còn shortlist nhỏ (Top 20-50/item) đều được phép Bulk SELECT SQL (gộp cả batch) — xem sơ đồ 2 để rõ vị trí từng bước trong pipeline.
- **Đã bỏ Redis khỏi kiến trúc** (mục 27 của plan) — Mapping Memory và Alias dictionary trước đây đọc qua Redis cache, nay đọc **trực tiếp SQL Server** (Bulk SELECT theo key, gộp batch), vì đây là tra cứu theo key có index chứ không phải quét toàn catalog nên không cần thêm một tầng cache riêng. Chi tiết pattern query xem mục 6 bên dưới.
- BE không biết gì về Qdrant/Python ML Service — toàn bộ nằm sau dbtservice (đúng cho cả 2 luồng); nhưng BE **có** biết dbtservice tồn tại và phải chủ động gọi sang cho Luồng 1 (khác Luồng 2/3 vốn chỉ proxy sẵn có).
- SQL Server ở đây vẽ gộp làm 1 node cho dễ nhìn — thực tế mỗi service dùng datasource/connection pool riêng dù cùng trỏ 1 DB vật lý (mục 0.4), xem chi tiết ở mục 7 phần data model bên dưới.

### 1.1. Hai luồng gọi vào Material Matching Service — chi tiết (mục 0.2/0.3/0.6)

> Có 3 luồng liên quan (hoặc dễ nhầm là liên quan) tới VTHH ở phía BE/FE — chỉ 2 luồng đầu thật sự chạm Material Matching Service; Luồng 3 không liên quan, nêu ở đây để tránh nhầm lẫn (bản trước từng nhầm luồng 3 là nơi trigger matching).

**Luồng 1 — "Tạo chứng từ" (màn Danh sách hóa đơn, quan trọng nhất về nghiệp vụ — mục 0.2b):**

```mermaid
sequenceDiagram
    participant FE as FE (list-invoice.component.ts)
    participant BE as BE ebweb (MaterialGoodsResource)
    participant DBT as dbtservice (MỚI — find-material-goods-by-names)
    participant MMS as Material Matching Service

    FE->>BE: POST /material-goods/find-all-by-list-name<br/>{ descriptions: string[] }
    BE->>DBT: POST /api/account-tax-new/find-material-goods-by-names<br/>(proxy RestTemplate, MỚI — mục 0.6 điểm 6)
    DBT->>MMS: gRPC match(descriptions) — relay, KHÔNG tự xử lý
    MMS-->>DBT: InvoiceMatchingResult (đã match: Top-1 + candidates)
    DBT-->>BE: List MaterialGoodsDTO theo đúng thứ tự descriptions (null nếu UNMATCHED)
    BE-->>FE: trả nguyên response — FE KHÔNG còn tự lọc localeCompare (mục 0.6 điểm 7)
```

**Luồng 2 — "Kết quả xử lý hóa đơn" (màn review sau đồng bộ, đã có sẵn — mục 0.2a):**

```mermaid
sequenceDiagram
    participant FE as FE (result-invoice.component.ts)
    participant BE as BE ebweb (route theo prefix, không đổi)
    participant DBT as dbtservice (SyncInvoiceServiceImpl)
    participant MMS as Material Matching Service

    FE->>BE: POST /api/account-tax-new/find-material-goods-map<br/>{ invoiceIDs: string[] }
    BE->>DBT: proxy nguyên trạng (route theo prefix, mục 0.3)
    DBT->>DBT: load description từ invoiceID
    DBT->>MMS: gRPC match(descriptions)
    MMS-->>DBT: InvoiceMatchingResult
    DBT-->>BE: JSON response (giữ format cũ)
    BE-->>FE: trả nguyên JSON, không transform (mục 0.3)
```

**Vì sao không để BE gọi thẳng Material Matching Service, bỏ qua dbtservice** (đã cân nhắc trước khi chốt): dbtservice đã có sẵn tiền lệ gRPC client (PPBillTax/SABillTax, mục 41) — thêm 1 lần gọi gRPC nữa vào đó rẻ hơn hẳn so với việc bắt BE (2198 file Java, **0 test** theo CLAUDE.md của BE) phải học gRPC lần đầu tiên. Giữ dbtservice làm cổng vào duy nhất cũng giúp Material Matching Service chỉ cần lo 1 nguồn gọi thay vì 2 (BE lẫn dbtservice), và cả 2 luồng dùng chung 1 chỗ convert response sang `MaterialGoodsDTO`. Đổi lại tốn thêm 1 hop nội bộ (BE→dbtservice, cùng mạng) — không đáng kể so với latency matching thật (embedding/Qdrant/cross-encoder).

**Luồng 3 — `/api/priority/submit` (KHÔNG liên quan VTHH, nêu để tránh nhầm lẫn — mục 0.3):** forward qua `TaxSyncService` tới dbtservice rồi xa hơn tới hệ thống GDT thật, xử lý việc nộp/đồng bộ ưu tiên hóa đơn — không đụng Material Matching Service.

---

## 2. Sơ đồ pipeline xử lý bên trong Material Matching Service

```mermaid
flowchart TB
    START(["Tax Item — MỌI item, không lọc trước (mục 0.6)"]) --> QU["Query Understanding<br/>Normalize / Alias / Unit / Tokenize (mục 11)"]

    QU --> HIST["Historical Retriever<br/>Bulk SELECT SQL Server theo key (mục 12.1/27)"]
    QU --> LEX["Exact / Lexical / Fuzzy Retriever<br/>Qdrant payload (mục 12.2-12.4)"]
    QU --> SEM["Semantic Retriever<br/>Qdrant dense+sparse, BGE-M3 (mục 12.5-12.6)"]

    HIST --> UNION["Candidate Union (mục 13)"]
    LEX --> UNION
    SEM --> UNION

    UNION --> BULK[("Bulk SELECT SQL Server<br/>WHERE ID IN (...), gộp batch — MỚI (mục 0.7/35)")]
    BULK --> ATTR["Attribute Validation<br/>HARD/SOFT attribute, có quyền reject (mục 14)"]
    ATTR --> CE["Cross-Encoder Reranker<br/>Vietnamese_Reranker, shortlist Top 20-50 (mục 15.1)"]
    CE --> FEAT["Feature Vector<br/>semantic+lexical+attribute+crossEncoder+habit (mục 15)"]
    FEAT --> WR["Weighted Ranking V1 / LTR V2 khi đủ data (mục 17-18)"]
    WR --> CONF{"Confidence Model (mục 19)"}

    CONF -->|"candidate rỗng"| UNM["UNMATCHED<br/>KHÔNG pre-fill"]
    CONF -->|"score cao + margin đủ"| AUTO["AUTO_MATCHED<br/>Top-1 pre-fill, ít cảnh báo"]
    CONF -->|"còn lại, vẫn có candidate"| SUG["SUGGESTED<br/>Top-1 VẪN pre-fill, cảnh báo review (mục 19/33)"]

    AUTO --> USER["User xem trên UI —<br/>giữ nguyên hoặc đổi candidate khác"]
    SUG --> USER
    UNM --> USER

    USER --> FB["Feedback API (mục 24)<br/>ghi MaterialGoodsMappingHistory"]
    FB --> MEM["Update MaterialGoodsMappingMemory (SQL, mục 31)"]
    FB --> TRAIN["Training data — Phase 6 Learning to Rank (mục 38)"]
```

**Đọc sơ đồ**:

- 3 retriever (Historical/Lexical/Semantic) chạy song song, không phụ thuộc nhau — hợp nhất ở Candidate Union. Lexical/Semantic (quét toàn catalog) **KHÔNG đụng SQL Server**, chỉ Qdrant (mục 0.7). Historical **có** đụng SQL Server — nhưng là Bulk SELECT theo key (mục 6), không phải quét catalog, nên không vi phạm mục 0.7.
- Ngay sau Candidate Union, khi candidate đã thu hẹp còn shortlist nhỏ, **được phép Bulk SELECT SQL Server** (gộp cả batch, KHÔNG lặp N+1) để lấy attribute chi tiết — đây là điểm khác với thiết kế "tuyệt đối 0 SQL" trước đó (mục 0.7 đã nới phạm vi). Vậy pipeline này có **2 điểm chạm SQL Server tách biệt**: Historical/Mapping Memory trước Candidate Union (theo key), và Bulk SELECT attribute sau Candidate Union (theo shortlist ID).
- Attribute Validation có quyền **reject tuyệt đối** — Cross-Encoder/Habit không được override (mục 33/42 nguyên tắc 19).
- `AUTO_MATCHED` và `SUGGESTED` đều pre-fill Top-1 — khác biệt chỉ là mức cảnh báo UI, không phải có-fill-hay-không (mục 19, quyết định đã chốt).
- Vòng phản hồi (feedback loop) quay lại nuôi cả Mapping Memory (ghi thẳng SQL Server, dùng ngay — mục 27) lẫn dữ liệu train cho Phase 6 (dài hạn).

---

## 3. Sơ đồ Outbox Sync — SQL Server → Qdrant (mục 25)

```mermaid
sequenceDiagram
    participant BE as ebweb200 (MaterialGoodsServiceImpl)
    participant SQL as SQL Server (bảng OutboxEvent)
    participant OW as Outbox Worker (Material Matching Service)
    participant ML as BGE-M3 Embedding Service
    participant QD as Qdrant

    BE->>SQL: UPDATE MaterialGoods + INSERT OutboxEvent (cùng transaction)
    loop Poll định kỳ (Spring Scheduler)
        OW->>SQL: đọc OutboxEvent WHERE status = PENDING
        OW->>OW: build search document (mục 10)
        OW->>ML: gọi /embed (dense + sparse, 1 lần gọi)
        ML-->>OW: dense vector + sparse weights
        OW->>QD: upsert (dense + sparse + payload gọn — chỉ đủ retrieval/filter, mục 9)
        alt Qdrant OK
            OW->>SQL: mark DONE
        else Qdrant lỗi
            OW->>SQL: giữ PENDING/FAILED — retry lần sau
        end
    end
```

**Đọc sơ đồ**: đây là luồng **bất đồng bộ**, không nằm trên đường match-time — SQL Server chỉ đóng vai trò data nguồn nạp vào Qdrant (mục 0.7). Nếu Qdrant tạm thời lỗi, event vẫn giữ nguyên trạng thái để thử lại, không mất dữ liệu.

---

## 4. Sơ đồ Batch Processing theo hóa đơn (mục 20/21)

```mermaid
flowchart TB
    INV["List&lt;SalesInvoice&gt;"] --> FLAT["Flatten item list"]
    FLAT --> BQP["Batch Query Processing"]
    BQP --> BML["Bulk Mapping Memory Lookup<br/>(SQL Server theo key, gộp batch — mục 0.7/27)"]

    BML -->|"high confidence"| SKIP["Dùng thẳng kết quả từ Memory"]
    BML -->|"unknown / low confidence"| EMB["Batch Embedding<br/>(BGE-M3, gộp nhiều item/1 request)"]

    EMB --> QBS["Qdrant Batch Search<br/>(payload gọn — chỉ đủ retrieval/filter, mục 9)"]
    QBS --> CIU["Candidate IDs Union"]
    CIU --> BULK2[("Bulk SELECT SQL Server<br/>WHERE ID IN (...), gộp CẢ BATCH — MỚI (mục 0.7/35)")]
    BULK2 --> AV["Attribute Validation<br/>(dùng data vừa Bulk SELECT — mục 14)"]
    AV --> BCR["Batch Cross-Encoder Rerank<br/>(gộp nhiều cặp (query,candidate)/1 request /rerank — mục 15.1)"]
    BCR --> RR["Reranking in-memory"]

    SKIP --> CC["Confidence Check"]
    RR --> CC
    CC --> AUTO2["AUTO"]
    CC --> SUG2["SUGGEST"]
    CC --> UNM2["UNMATCHED"]
    AUTO2 --> UF["User feedback"]
    SUG2 --> UF
    UNM2 --> UF
```

**Đọc sơ đồ**: nguyên tắc xuyên suốt là **tránh N+1** (mục 8, mục 42 nguyên tắc 8) — mọi bước tốn round-trip (embedding, Qdrant search, cross-encoder rerank, **Bulk Mapping Memory Lookup**, **Bulk SELECT attribute shortlist**) đều gộp batch cho toàn bộ item của cả lô hóa đơn, không lặp tuần tự từng dòng. Bulk Mapping Memory Lookup là tra cứu theo key (chạy trước Candidate Union); Bulk SELECT attribute chỉ chạy trên shortlist sau Candidate Union (Top 20-50/item, không phải toàn catalog) — cả 2 đều đúng phạm vi mục 0.7, không dùng cache nào (mục 27).

---

## 5. Sơ đồ Cold Start Strategy (mục 30)

```mermaid
flowchart LR
    subgraph ColdUser["Cold Start — User mới"]
        direction LR
        U1["User history<br/>unavailable"] --> U2["Company + Partner<br/>history"] --> U3["Company<br/>history"] --> U4["Global /<br/>Pure Retrieval"]
    end

    subgraph ColdCompany["Cold Start — Company mới"]
        direction LR
        C1["No company<br/>history"] --> C2["Exact / Lexical / Semantic /<br/>Attribute Retrieval"]
    end
```

**Đọc sơ đồ**: khi thiếu lịch sử ở tầng hẹp nhất (User), hệ thống lùi dần ra tầng rộng hơn (Company+Partner → Company → Pure Retrieval) thay vì trả `UNMATCHED` ngay — chỉ khi Company cũng hoàn toàn mới thì mới phụ thuộc hoàn toàn vào retrieval thuần (không có habit signal nào).

---

## 6. Tra cứu Mapping Memory / Alias — SQL Server trực tiếp, không qua cache (mục 27)

> Bản trước dùng Redis làm cache đọc nhanh cho 2 nguồn dữ liệu này. Đã bỏ Redis khỏi kiến trúc (mục 27 của plan) — lý do: đây là tra cứu **theo key có index** (không phải quét toàn catalog), nên Bulk SELECT SQL Server một lần cho cả batch đã đủ rẻ, không cần thêm một tầng hạ tầng cache riêng chỉ để tiết kiệm một round-trip vốn đã rẻ.

### 6.1. Mapping Memory (habit score)

Đọc theo đúng 3 tầng ưu tiên của mục 12.1 (Company+Partner > Company > User), nhưng giờ là 1 (hoặc vài) câu `SELECT` gộp cho **toàn bộ item trong batch**, không phải lookup Redis từng key:

```sql
-- 1 lần cho cả batch — truyền danh sách QueryFingerprint của MỌI item cần tra
SELECT CompanyID, PartnerTaxCode, UserID, QueryFingerprint, MaterialGoodsID, Confidence, Frequency, LastUsedDate
FROM MaterialGoodsMappingMemory
WHERE CompanyID = @companyId
  AND QueryFingerprint IN (@fp1, @fp2, ..., @fpN)
```

Kết quả trả về gộp trong bộ nhớ theo đúng thứ tự ưu tiên (Company+Partner trước, rồi Company, rồi User) — không cần round-trip riêng cho từng tầng. Bắt buộc có index hỗ trợ:

```text
IX_MappingMemory_CompanyPartnerQuery  ON (CompanyID, PartnerTaxCode, QueryFingerprint)
IX_MappingMemory_CompanyQuery         ON (CompanyID, QueryFingerprint)
IX_MappingMemory_UserQuery            ON (UserID, QueryFingerprint)
```

Ghi/update (mục 31) diễn ra ngay khi feedback được ghi — không còn khái niệm "refresh cache", dữ liệu đọc lần sau luôn là bản mới nhất.

### 6.2. Alias Dictionary

Tương tự — gom toàn bộ token/alias cần tra của cả batch thành 1 câu `SELECT`:

```sql
SELECT Alias, CanonicalValue, CompanyID
FROM MaterialAlias
WHERE Alias IN (@a1, @a2, ..., @aN)
  AND (CompanyID = @companyId OR CompanyID IS NULL)
```

Ưu tiên `CompanyID = @companyId` (company-specific) trước, fallback `CompanyID IS NULL` (global) nếu không có — xử lý trong bộ nhớ sau khi lấy kết quả về, đúng thứ tự mục 8.4. Cần index `IX_MaterialAlias_Alias ON (Alias, CompanyID)`.

Không cần TTL/invalidate gì cả (khác Redis) — vì không có bản sao dữ liệu nào ngoài chính bảng SQL, alias mới/sửa (mục 44 — admin approve) có hiệu lực ngay ở lần query kế tiếp.

### 6.3. Vì sao chấp nhận được (không cần cache)

```text
- Cả 2 câu SELECT trên đều CHỈ chạy 1 lần/batch (gộp toàn bộ item), không phải N lần theo item
  -> đúng nguyên tắc tránh N+1 (mục 42-8), giống hệt Bulk SELECT shortlist (mục 0.7/35)
- Có index đúng theo pattern truy vấn -> chi phí gần với 1 lookup Redis, chỉ khác là qua network
  SQL Server thay vì network Redis — không phải "chậm hơn nhiều bậc" như so sánh ngây thơ SQL vs Redis
- Nếu sau này đo thực tế thấy đây là bottleneck thật (không phải lo ngại lý thuyết), có thể thêm cache
  sau — interface repository (mục 22.2 của plan) đã tách sẵn, đổi implementation không ảnh hưởng logic gọi
```

---

## 7. Data Model SQL Server — bảng mới & quan hệ (mục 8)

> **Cập nhật (mục 0.7 nới phạm vi)**: `MaterialGoods` giờ được Material Matching Service đọc theo **2 đường** thay vì 1 — bất đồng bộ qua Outbox (đồng bộ vào Qdrant, không đổi) VÀ **đồng bộ qua Bulk SELECT** ngay trong request match, nhưng chỉ cho shortlist nhỏ sau Candidate Union (mục 14/35), không phải toàn bảng.

```mermaid
erDiagram
    MaterialGoods ||--o{ MaterialGoodsMappingHistory : "MaterialGoodsID (mỗi lần match/feedback)"
    MaterialGoods ||--o{ MaterialGoodsMappingMemory : "MaterialGoodsID (mỗi tổ hợp Company/User/Partner/Query)"
    MaterialGoods ||--o{ OutboxEvent : "AggregateID (mỗi lần CRUD)"

    MaterialGoods {
        uniqueidentifier ID PK
        uniqueidentifier CompanyID
        uniqueidentifier MaterialGoodsCategoryID
        nvarchar MaterialGoodsCode
        nvarchar MaterialGoodsName
        uniqueidentifier UnitID
        bit IsActive
    }

    MaterialGoodsMappingHistory {
        bigint ID PK
        uniqueidentifier CompanyID
        varchar UserID
        varchar PartnerTaxCode
        varchar InvoiceID
        varchar ExternalItemID
        nvarchar RawInput
        nvarchar NormalizedInput
        uniqueidentifier MaterialGoodsID FK
        int SelectedRank
        bit WasTop1
        bit WasAutoMatched
        float FinalScore
        datetime CreatedDate
    }

    MaterialGoodsMappingMemory {
        bigint ID PK
        uniqueidentifier CompanyID
        varchar UserID
        varchar PartnerTaxCode
        varchar QueryFingerprint
        uniqueidentifier MaterialGoodsID FK
        int Frequency
        float WeightedFrequency
        float Confidence
        datetime LastUsedDate
    }

    MaterialAlias {
        bigint ID PK
        uniqueidentifier CompanyID
        nvarchar Alias
        nvarchar CanonicalValue
        varchar AliasType
        datetime CreatedDate
    }

    OutboxEvent {
        bigint ID PK
        varchar AggregateType
        uniqueidentifier AggregateID FK
        varchar EventType
        nvarchar Payload
        varchar Status
        int RetryCount
        datetime CreatedDate
    }
```

**`MaterialAlias` cố tình KHÔNG có đường nối tới `MaterialGoods`** — đây là dictionary tra cứu từ/cụm từ độc lập (XM → xi măng, HT → hà tiên), dùng ở bước Query Understanding (mục 11) **trước khi** biết candidate MaterialGoods nào cả, nên không có FK tự nhiên.

### Vì sao mỗi bảng phải là bảng riêng, không gộp thành cột của `MaterialGoods`

| Bảng | Quan hệ với MaterialGoods | Vì sao không thể là cột |
|---|---|---|
| `MaterialGoodsMappingHistory` | 1 MaterialGoods — N history (mỗi lần match/feedback 1 dòng, append-only) | Là **log sự kiện theo thời gian** — 1 MaterialGoods bị match hàng trăm/nghìn lần, mỗi lần có invoice/user/score khác nhau. Nhét vào cột sẽ ghi đè, mất sạch lịch sử — trong khi lịch sử này chính là dữ liệu train cho Phase 6 (mục 18/38). |
| `MaterialGoodsMappingMemory` | N-N thực sự: 1 MaterialGoods có thể có nhiều dòng memory (theo từng Company/User/Partner/Query khác nhau); 1 query pattern cũng có thể trỏ tới nhiều MaterialGoods (đang cạnh tranh) | Không có "1 giá trị duy nhất" để đặt vào cột — phụ thuộc đồng thời vào 4 chiều (Company, User, Partner, QueryFingerprint), đúng bản chất bảng cross-reference. |
| `MaterialAlias` | Không có quan hệ trực tiếp — độc lập hoàn toàn | Alias là khái niệm ở tầng **từ/cụm từ**, không gắn với 1 MaterialGoods cụ thể nào (vd "XM" áp dụng cho rất nhiều sản phẩm xi măng khác nhau). |
| `OutboxEvent` | 1 MaterialGoods — N event (mỗi lần CRUD 1 event, rồi bị xoá/archive sau khi xử lý xong) | Đây là **hàng đợi (queue)** theo đúng Outbox pattern — về bản chất là danh sách việc-cần-làm đang chờ xử lý, không phải thuộc tính tĩnh của MaterialGoods. |

**Kết luận**: không bảng nào trong 4 bảng này gộp được thành cột của `MaterialGoods` mà không phá vỡ mô hình — lý do luôn là cardinality (1-N hoặc N-N), không phải do quy ước tuỳ tiện.

**Lịch sử quyết định**: từng đề xuất bỏ hẳn bảng SQL `MaterialGoodsMappingMemory` (mục 8.3) — vì bản chất nó chỉ là **aggregate tính lại được từ `MaterialGoodsMappingHistory`** (mục 42 nguyên tắc 7) — và giữ toàn bộ aggregate đó chỉ trong Redis ZSET, không qua bảng SQL trung gian. Đã quyết định **giữ nguyên bảng SQL** (an toàn hơn khi chưa quen vận hành một kho dữ liệu ngoài SQL làm nguồn chính). Sau đó Redis bị bỏ khỏi kiến trúc hoàn toàn (mục 27 của plan) — bảng `MaterialGoodsMappingMemory` giờ không chỉ là "nguồn gốc an toàn hơn cache" mà là **nguồn đọc trực tiếp duy nhất**, không qua bất kỳ cache nào (mục 6 ở trên).
