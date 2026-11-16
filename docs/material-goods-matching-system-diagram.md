# Material Goods Matching — System Diagrams

> Cập nhật theo code: 2026-10-14
> Sơ đồ 1 mô tả các nhánh runtime; 2–4 chi tiết nhánh legacy/tích hợp; 5 và 8 mô tả CDC/reindex; 9 là TEI hybrid hiện có, 10 là online A/B. Xem [hiện trạng và evidence](README.md).

## 1. Kiến trúc runtime hiện tại

```mermaid
flowchart LR
    FE["Angular FE"]
    BE["BE ebweb"]
    DBT["dbtservice"]
    MMS["Material Matching Service"]
    SQL[("SQL Server")]
    ES[("Elasticsearch")]
    EMB["TEI embedding :8093"]
    RERANK["TEI reranker :8094"]

    FE -->|"REST: auto-fill / combo-box"| BE
    BE -->|"gRPC: FindMaterialGoodsByNames"| DBT
    DBT -->|"gRPC: Match"| MMS
    MMS -->|"legacy / fallback: pool + unit rows"| SQL
    MMS -->|"hybrid: BM25 + kNN"| ES
    MMS -->|"query embedding"| EMB
    MMS -->|"ambiguous non-exact shortlist"| RERANK

    SQL -.->|"MaterialAlias / MappingHistory nếu đã migrate"| MMS
```

Profile `dev` hiện mặc định `HYBRID`, TEI embedding, attributes/reranker/indexer/normalizer bật; property class mặc định search tắt/`LEGACY`, production chưa bật semantic tường minh. Hybrid lỗi fallback toàn request; hybrid trả rỗng ở riêng một query thì chỉ query đó fallback. ONNX là provider cấu hình thay thế, không tự chuyển khi TEI lỗi. Không tự viết ML Service.

Request readiness chỉ kiểm tra read alias tồn tại. Local có artifact reindex generation `000002` READY ngày 05/09/2026, tổng `54.777` active documents; artifact ngoài Git này không xác nhận alias hiện còn healthy hoặc staged/production đã rollout.

Vai trò:

- FE gửi mô tả và hiển thị Top-1/Top-K.
- BE giữ REST contract cho FE và ghép candidate vào API combo-box generic.
- dbtservice chuyển context/protobuf và giữ cả matched/candidates.
- Material Matching Service chọn legacy/hybrid, normalize, xếp hạng, fallback và evaluation telemetry.
- SQL Server là nguồn dữ liệu VTHH thật.

## 2. Luồng auto-fill hàng loạt — chi tiết nhánh legacy

```mermaid
sequenceDiagram
    participant FE as Angular FE
    participant BE as BE MaterialGoodsResource
    participant DBT as dbtservice gRPC service
    participant MMS as Material Matching Service
    participant SQL as SQL Server

    FE->>BE: POST /api/material-goods/find-all-by-list-name<br/>descriptions[]
    BE->>DBT: FindMaterialGoodsByNames<br/>companyId, userId, group + typeApp metadata
    DBT->>MMS: Match(descriptions)<br/>routing-key metadata
    MMS->>SQL: SELECT active MaterialGoods<br/>WHERE CompanyID = ?
    SQL-->>MMS: candidate pool

    loop Mỗi description
        MMS->>MMS: normalize + Exact/Jaccard/Levenshtein
        MMS->>MMS: union, sort, lấy Top-5
        MMS->>SQL: resolve unit rows cho shortlist IDs
        SQL-->>MMS: MaterialGoodsDTO unit rows
    end

    MMS-->>DBT: matched Top-1 + candidate groups 2..5
    DBT-->>BE: MaterialGoodsGroup.rows + candidates
    BE-->>FE: nhóm unit rows của Top-1 theo đúng index
    FE->>FE: auto-fill Top-1
```

Candidate không bị trộn vào mảng unit rows trả cho luồng auto-fill. Nếu trộn, FE có thể hiểu candidate là đơn vị tính khác của cùng một VTHH.

Ở nhánh hybrid, Engine lấy candidate và unit rows từ document Elasticsearch thay cho candidate pool/resolve SQL. Đường tích hợp FE/BE/dbtservice ở sơ đồ là contract đã ghi nhận trước đây; cần xác nhận branch/deployment riêng, không suy ra end-to-end đang chạy chỉ từ repo Engine.

## 3. Luồng mở combo-box để chọn lại

```mermaid
sequenceDiagram
    participant FE as combo-box-v2
    participant BE as UtilsResource / UtilsRepository
    participant DBT as dbtservice
    participant MMS as Material Matching Service
    participant SQL as SQL Server

    FE->>BE: GET /api/combo-box/getAll-page<br/>nameCategory=MaterialGoods<br/>textSearch + rawDescription

    par Danh sách combo bình thường
        BE->>SQL: query MaterialGoods theo textSearch
        SQL-->>BE: normal list
    and Candidate theo mô tả gốc
        BE->>DBT: FindMaterialGoodsByNames(rawDescription)
        DBT->>MMS: Match(rawDescription)
        MMS->>SQL: candidate pool + unit rows
        SQL-->>MMS: catalog data
        MMS-->>DBT: Top-1 + candidates
        DBT-->>BE: matched rows + candidate groups
    end

    BE->>BE: đưa Top-1 lên đầu
    BE->>BE: nối candidate theo score order
    BE->>BE: dedupe theo MaterialGoods ID
    BE-->>FE: danh sách combo đã ghép
    FE->>FE: user giữ Top-1 hoặc chọn candidate khác
```

Quy tắc `textSearch`:

```mermaid
flowchart TD
    OPEN["Mở combo-box"] --> CHECK{"textSearch rỗng<br/>hoặc bằng mã Top-1?"}
    CHECK -->|Có| INITIAL["Lần mở đầu: giữ đủ Top-5"]
    CHECK -->|Không| SEARCH["User đang tìm kiếm thật"]
    SEARCH --> FILTER["Lọc normal list và candidate<br/>theo text đã gõ"]
```

## 4. Pipeline lexical — LEGACY, SHADOW response và fallback

```mermaid
flowchart TD
    REQ["MatchRequest<br/>descriptions + CompanyID"]
    POOL["Load active candidate pool<br/>một lần/request"]

    REQ --> POOL
    POOL --> EACH{"Mỗi description"}
    EACH --> EMPTY{"Description rỗng<br/>hoặc pool rỗng?"}
    EMPTY -->|Có| UNMATCHED["UNMATCHED<br/>không pre-fill"]
    EMPTY -->|Không| QP["Query processing<br/>normalize, alias, unit, tokenize"]

    QP --> EX["Exact Retriever<br/>code/name"]
    QP --> TOK["Token-set Jaccard<br/>code/name"]
    QP --> FUZ["Normalized Levenshtein<br/>code/name"]

    EX --> UNION["Candidate Union<br/>dedupe ID, giữ max score"]
    TOK --> UNION
    FUZ --> UNION

    UNION --> SORT["Sort score DESC<br/>tie-break code, ID"]
    SORT --> TOP5["Top-5"]
    TOP5 --> TOP1["Top-1 = matched<br/>pre-fill"]
    TOP5 --> CAND["Hạng 2..5 = candidates<br/>cho phép chọn lại"]
    TOP1 --> SUG["Status SUGGESTED"]
    CAND --> SUG
```

### Công thức đang dùng

```text
ExactScore = 1.0 nếu code hoặc name khớp sau normalize

Jaccard(A, B) = |A ∩ B| / |A ∪ B|

FuzzyScore(a, b)
    = 1 - LevenshteinDistance(a, b) / max(length(a), length(b))

CandidateScore
    = max(ExactScore, TokenSetScore, FuzzyScore)
```

Mọi VTHH trong pool đều được chấm điểm, kể cả score 0. Vì thế:

```text
catalog không rỗng + description không rỗng
    => luôn có Top-1
    => coverage auto-fill 100%
    != accuracy ngữ nghĩa 100%
```

### UUID/CompanyID

```mermaid
flowchart LR
    JWT["JWT CompanyID<br/>Java UUID"] --> GRPC["gRPC company_id"]
    GRPC --> HIB["Hibernate UUID binding"]
    HIB --> SQLID["SQL Server uniqueidentifier"]

    BAD["CONVERT varchar + UUIDCharType"] -.->|"Sai byte order<br/>pool rỗng"| SQLID
```

Phải dùng named result mapping và bind UUID trực tiếp. Không chuyển UUID sang chuỗi SQL để tự map.

## 5. CDC + Kafka + semantic — đang triển khai

### 5.0. Provisioning theo môi trường

```mermaid
flowchart LR
    subgraph LOCAL["Local — đã triển khai hạ tầng"]
        COMPOSE["Source-controlled infra config<br/>Docker Compose / deployment manifests"]
        KRAFT["Kafka KRaft<br/>broker + controller + persistent disk"]
        CONNECT["Kafka Connect<br/>SQL Server CDC / Debezium plugin"]
        TOPICS["Connect internal + raw + dirty<br/>retry + DLQ topics"]
        UI["Kafka UI<br/>localhost:8081"]

        COMPOSE --> KRAFT
        COMPOSE --> CONNECT
        KRAFT --> TOPICS
        CONNECT --> TOPICS
        KRAFT --> UI
        CONNECT --> UI
    end

    subgraph NONPROD["Dev / UAT — chưa provision"]
        SECURITY["KRaft topology + persistent disk<br/>SASL/SSL + ACL + secrets"]
        OBS["Broker / Connect / consumer<br/>metrics + alerts"]
    end

    subgraph PROD["Production — cluster đã có"]
        PCLUSTER["Kafka dùng chung"]
        ONBOARD["Onboard Matching Engine<br/>topics + ACL/quota + Connect config + dashboard"]
        PCLUSTER --> ONBOARD
    end


```

Kafka broker đơn lẻ không đủ cho CDC. Non-production chỉ sẵn sàng khi Kafka Connect có connector plugin, SQL Server CDC đã enable, topic bootstrap và smoke test produce-consume đều pass. Production tái sử dụng cluster hiện có nhưng vẫn cần onboarding tài nguyên riêng cho Matching Engine.

### 5.1. Incremental synchronization

```mermaid
flowchart LR
    subgraph SOURCES["Nhiều DB cluster / backend"]
        SQL1[("SQL Server A")]
        SQL2[("SQL Server B")]
        OTHER[("Backend khác")]
    end

    SQL1 --> C1["CDC Connector<br/>LSN"]
    SQL2 --> C2["CDC Connector<br/>LSN"]
    OTHER --> C3["Source Connector<br/>WAL / binlog / equivalent"]

    C1 --> RAW["Kafka raw catalog CDC topics<br/>MaterialGoods / ConvertUnit / Unit"]
    C2 --> RAW
    C3 --> RAW
    C1 --> ARAW["Raw MaterialAlias topics"]
    C2 --> ARAW

    RAW --> NORM["Consumer group<br/>material-change-normalizer-v1<br/>6 raw workers"]
    ARAW --> NORM
    NORM --> DIRTY["Compacted topic<br/>material-goods-dirty-v1"]
    NORM --> ADIRTY["Compacted topic<br/>material-alias-dirty-v1"]
    NORM -. transient .-> NRETRY["Retry topics<br/>1m → 10m → 1h → 1h"]
    NRETRY -. reload raw identity .-> NORM
    NORM -. poison .-> NDLQ["Normalizer DLQ<br/>retention = infinite"]
    NORM -. unknown .-> PAUSE["Diagnostic copy + pause partition<br/>no offset commit"]
    DIRTY --> INDEXER["Consumer group<br/>material-search-indexer-v1"]

    INDEXER -->|"reload aggregate mới nhất"| SQL1
    INDEXER -->|"route theo sourceId"| SQL2
    INDEXER -->|"route theo sourceId"| OTHER
    INDEXER --> EMB["Batch Embedding"]
    EMB --> IDX[("Search / Vector Index")]

    INDEXER -.-> RETRY["Kafka retry topics"]
    RETRY -.-> INDEXER
    INDEXER -.-> DLQ["Kafka DLQ"]
```

Kafka thay thế Redis orchestration trong data plane: partition assignment điều phối worker, consumer offset là indexing watermark, consumer lag thể hiện backpressure, retry/DLQ topic xử lý lỗi và offset cho phép replay.

### 5.2. Eventual consistency của aggregate

```mermaid
flowchart TD
    MG["CDC: MaterialGoods change"] --> MID["MaterialGoodsID"]
    MGU["CDC: MaterialGoodsConvertUnit change"] --> MID
    UNIT["CDC: Unit change"] --> FAN["Resolve affected MaterialGoods IDs<br/>fan-out theo batch"]
    ALIAS["CDC: MaterialAlias change"] --> AKEY["Alias dirty key<br/>sourceId|GLOBAL/companyId|alias"]
    FAN --> MID

    MID --> KEY["Dirty key<br/>sourceId|companyId|materialGoodsId"]
    KEY --> COAL["Debounce / coalesce"]
    COAL --> LOAD["Reload MaterialGoods + Unit + ConvertUnit<br/>từ source DB"]
    LOAD --> ACTIVE{"Còn active?"}
    ACTIVE -->|Có| UPSERT["Embedding + upsert document"]
    ACTIVE -->|Không| DELETE["Delete document"]
    AKEY --> ACACHE["Refresh/invalidate alias scope<br/>không rebuild toàn catalog"]
```

Không cần ghép các row event thành một distributed transaction. Consumer chỉ cần cuối cùng build index từ trạng thái aggregate mới nhất.

### 5.3. Full reindex trong khi production vẫn ghi dữ liệu

```mermaid
sequenceDiagram
    participant DB as Source DB
    participant CDC as CDC Connector
    participant K as Kafka
    participant R as Full Reindex Job
    participant I as Indexer Consumer
    participant IDX as Search / Vector Index

    CDC->>CDC: Ghi vector offset L0
    R->>DB: Keyset scan snapshot
    DB-->>R: Aggregate batches
    R->>IDX: Build/embedding/bulk upsert snapshot

    loop Production tiếp tục thay đổi
        DB->>CDC: committed changes
        CDC->>K: raw CDC events từ L0
    end

    R->>R: Snapshot hoàn thành
    CDC->>CDC: Ghi vector barrier L1
    K->>I: Replay events L0..L1
    I->>IDX: Idempotent upsert/delete
    I->>K: Commit offsets sau khi batch thành công
    I->>I: Mọi partition >= L1 → caught-up
```

Kafka retention phải lớn hơn thời gian full reindex tối đa cộng outage window và safety margin.

### 5.4. Watermark model

```mermaid
flowchart LR
    SW["Source capture watermark<br/>LSN / WAL / binlog per source"]
    KW["Kafka indexing watermark<br/>committed offset per topic-partition"]
    SB["Snapshot barrier<br/>vector offsets L0 / L1"]

    SW --> KW --> SB
```

Không có một global watermark đáng tin cậy giữa các cluster độc lập. Tiến độ phải lưu theo `sourceId + topic + partition`. Consumer xử lý at-least-once; document key `sourceId + companyId + materialGoodsId` và source position/version bảo đảm idempotency.

### 5.5. Hybrid semantic retrieval sau khi index sẵn sàng

```mermaid
flowchart LR
    Q["Description"] --> LEX["Lexical retrieval<br/>Exact + Jaccard/BM25 + Fuzzy"]
    Q --> EMBQ["TEI Query Embedding<br/>(local implemented; rollout gated)"]
    EMBQ --> SEM["Vector kNN Retrieval"]
    IDX2[("Search / Vector Index")] --> SEM
    LEX --> HCU["Hybrid Candidate Union"]
    SEM --> HCU
    HCU --> ATTR["Attribute Validation"]
    ATTR --> RR["TEI Cross-Encoder Rerank<br/>(Phase 3)"]
    RR --> HTK["Top-1 + Top-K"]
```

Kafka/CDC/normalizer/indexer chạy nền, không nằm trực tiếp trên request path; request hybrid đọc Elasticsearch và gọi TEI. Full Phase 3 pass local held-out gate với shortlist `5`, margin `0,01`. Dev/UAT security, monitoring và staged rollout cần kiểm chứng riêng.

## 6. Contract xuyên các tầng

```mermaid
flowchart LR
    ENGINE["Engine<br/>InvoiceMatchingResult"]
    DBT["dbtservice<br/>MaterialGoodsMatchResult"]
    LOOKUP["Lookup proto<br/>MaterialGoodsGroup"]
    BEOLD["BE method cũ<br/>Top-1 rows"]
    BENEW["BE method mới<br/>matched + candidates"]
    AUTOFILL["Auto-fill API"]
    COMBO["Combo-box API"]

    ENGINE -->|"matched + candidates"| DBT
    DBT -->|"matched + candidates"| LOOKUP
    LOOKUP --> BEOLD
    LOOKUP --> BENEW
    BEOLD --> AUTOFILL
    BENEW --> COMBO
```

Nguyên tắc:

- Engine quyết định thứ tự score.
- dbtservice/BE/FE không sort lại.
- Dedupe theo MaterialGoods ID.
- `rows` trong một group là các đơn vị tính của cùng một VTHH.
- `candidates` là các VTHH khác, mỗi candidate có group unit rows riêng.

## 7. Verification path

```mermaid
flowchart LR
    T1["9 unit tests"] --> T2["Direct gRPC engine<br/>Top-1 + 4 candidates"]
    T2 --> T3["Direct gRPC dbtservice<br/>rows + candidate groups"]
    T3 --> T4["REST 172 descriptions<br/>172 non-empty"]
    T4 --> T5["Combo-box Album<br/>5 items, Album first"]
```

Chuỗi này xác nhận implementation và contract. Đánh giá semantic quality cần một tập query có nhãn và các metric Precision@1/Recall@5 riêng.

## 8. Runtime Hybrid MVP local — ONNX baseline

```mermaid
flowchart LR
    DB1[(EB99_GR1)] --> DZ1[Debezium connector GR1]
    DB2[(EB99_GR2)] --> DZ2[Debezium connector GR2]
    DZ1 --> RAW[8 raw CDC topics]
    DZ2 --> RAW
    RAW --> N[material-change-normalizer-v1]
    N --> DIRTY[material-goods-dirty-v1]
    DIRTY --> I[material-search-indexer-v1]
    I -->|route sourceId| DB1
    I -->|route sourceId| DB2
    I --> E1[Local ONNX passage embedding]
    I -->|external version offset + 2| ES[(Elasticsearch write alias)]

    Q[Descriptions] --> QP[QueryProcessor + DB aliases]
    QP --> BM[BM25 Top-50]
    QP --> E2[Local ONNX query embedding]
    E2 --> KN[kNN Top-50 / candidates 200]
    ES --> BM
    ES --> KN
    BM --> RRF[RRF k=60 + exact override]
    KN --> RRF
    RRF --> MODE{mode}
    MODE -->|shadow| LEG[Return legacy]
    MODE -->|hybrid + READY + gate| TOP[Top-1 + four candidates]
    MODE -->|ES/model failure| LEG
```

```mermaid
sequenceDiagram
    participant C as Reindex CLI
    participant K as Kafka
    participant I as Indexer
    participant DB as Source DBs
    participant ES as New index generation

    C->>ES: Create generation + switch write alias
    C->>K: Capture vector L0
    par Snapshot
        C->>DB: Keyset scan 500
        C->>ES: Upsert external version 1
    and Live CDC
        K->>I: Dirty events
        I->>ES: Upsert/tombstone external version offset+2
    end
    C->>K: Capture vector L1
    C->>K: Wait committed offsets per partition >= L1
    C->>ES: Validate count/dimension and atomic switch read alias
```

Sơ đồ ONNX trên là baseline lịch sử; dev hiện dùng TEI ở sơ đồ 9. Artifact local READY ngày 05/09/2026 được ghi sau L1/count check và alias activation; không dùng artifact lịch sử thay cho kiểm tra staged hoặc live alias. Môi trường mới bootstrap `LEGACY`, kiểm tra READY/coverage rồi shadow trước rollout.

## 9. Kiến trúc TEI hiện có — hai service độc lập

```mermaid
flowchart LR
    DIRTY[material-goods-dirty-v1] --> IDX[material-search-indexer-v1]
    IDX -->|batch passage: max 32| TEIE["TEI Embedding :8093<br/>multilingual-e5-small<br/>pinned revision"]
    TEIE -->|384d normalized vector| ES[(Elasticsearch)]

    Q[Descriptions] --> QP[QueryProcessor + aliases]
    QP -->|batch query:| TEIE
    QP --> BM[BM25 Top-50]
    TEIE --> KN[kNN Top-50]
    ES --> BM
    ES --> KN
    BM --> RRF[RRF k=60]
    KN --> RRF
    RRF --> ATTR[Attribute validation]
    ATTR -->|Top-N pairs| TEIR["TEI Reranker :8094 (Phase 3)<br/>gte-multilingual-reranker-base<br/>pinned revision"]
    TEIR --> EXACT[Exact code/name override]
    EXACT --> TOP[Top-1 + Top-5]

    TEIE -.->|query failure| LF[Lexical-only / legacy fallback]
    TEIR -.->|timeout / 429 / 5xx| EXACT
    TEIR -.->|circuit open| EXACT
```

Hai model không chạy chung một process:

```mermaid
flowchart TB
    HF1["Hugging Face<br/>embedding model + commit SHA"] --> E["tei-embedding<br/>independent CPU/GPU/replicas"]
    HF2["Hugging Face<br/>reranker model + commit SHA"] --> R["tei-reranker<br/>independent CPU/GPU/replicas"]
    MMS[Material Matching Service] --> E
    MMS --> R
    INDEXER[Indexer] --> E
```

Quy tắc chuyển đổi:

- Phase 2.9 đã thêm `TeiEmbeddingProvider` sau interface `EmbeddingProvider`; local endpoint là `8093`, không đổi Matching Engine HTTP `8084` hoặc gRPC `9095`.
- Indexer chỉ commit Kafka offset sau Elasticsearch ACK hoặc retry/DLQ ACK; lỗi TEI transient không được làm mất dirty event.
- Đổi embedding model/revision bắt buộc tạo index generation mới và full reindex trước khi switch alias.
- Đổi reranker không cần reindex nhưng phải chạy lại evaluation và rollout bằng feature flag.
- Reranker chỉ sắp lại shortlist liên quan; response vẫn là `SUGGESTED` với Top-1 + Top-5, không dùng confidence để auto-map.
- ONNX chỉ được gỡ sau khi TEI pass golden-vector parity, accuracy, latency, fallback và staged full-reindex.

## 10. Online A/B evaluation — mặc định tắt

```mermaid
flowchart TD
    REQ[Match + routing-key + experiment_key] --> ELIG{Flag / allowlist / source / key hợp lệ?}
    ELIG -->|Không| GLOBAL[Global LEGACY / SHADOW / HYBRID]
    ELIG -->|Có| READY{Read alias tồn tại?}
    READY -->|Không hoặc check lỗi| GLOBAL
    READY -->|Có| ASSIGN[SHA-256 salted sticky assignment]
    ASSIGN --> CTRL[CONTROL: legacy]
    ASSIGN --> TRT[TREATMENT: full Phase 3 hybrid]
    TRT --> FAIL{Hybrid lỗi hoặc query rỗng?}
    FAIL -->|Lỗi request| ALL[Legacy toàn request]
    FAIL -->|Query rỗng| ROW[Legacy riêng query]
    ALL --> FALL[TREATMENT_FALLBACK]
    ROW --> FALL
    FAIL -->|Không| EXP[Exposure cho unique raw description]
    CTRL --> EXP
    FALL --> EXP
    EXP --> RES[Top-1 + tối đa 4 candidates + exposure/required]
    EXP --> LOG[Privacy-safe stdout / rolling JSONL]
```

```mermaid
sequenceDiagram
    participant Caller as FE/BE/dbtservice integration
    participant Engine as Matching Engine
    participant Log as Evaluation JSONL
    participant DB as MappingHistory SQL
    Caller->>Caller: Thu rating + selected/presented IDs
    Caller->>Caller: Commit chứng từ thành công
    Caller->>Engine: SubmitFeedback(exposureId, eventId, rating, IDs)
    Engine->>Log: HMAC-safe feedback event / dedup
    Engine->>DB: Thử ghi raw input và ID nghiệp vụ
    Engine-->>Caller: success nếu history save hoặc evaluation logged
```

Assignment dùng SHA-256 có salt; HMAC-SHA256 chỉ dùng cho định danh trong event privacy. Duplicate description cùng call dùng chung exposure; call mới có exposure mới. Exposure context/dedup chỉ là cache memory, không phải durable/shared state. UI rating và post-commit delivery là việc tích hợp ngoài Engine. Xem [online evaluation](online-semantic-search-evaluation.md) để biết cache loss, kill switch và decision gate.
