# Material Goods Matching — System Diagrams

> Cập nhật: 2026-08-20
> Các sơ đồ 1–4 mô tả **hệ thống đang chạy**. Sơ đồ 5 là roadmap CDC + Kafka + semantic **chưa triển khai**. Kafka chỉ có ở production; local/dev/UAT phải dựng mới toàn bộ broker KRaft, Kafka Connect, topic và monitoring.

## 1. Kiến trúc runtime hiện tại

```mermaid
flowchart LR
    FE["Angular FE"]
    BE["BE ebweb"]
    DBT["dbtservice"]
    MMS["Material Matching Service"]
    SQL[("SQL Server")]

    FE -->|"REST: auto-fill / combo-box"| BE
    BE -->|"gRPC: FindMaterialGoodsByNames"| DBT
    DBT -->|"gRPC: Match"| MMS
    MMS -->|"candidate pool + unit rows"| SQL

    SQL -.->|"MaterialAlias / MappingHistory nếu đã migrate"| MMS
```

Không có Elasticsearch, OpenSearch, vector database, embedding service hoặc cross-encoder trong runtime hiện tại.

Vai trò:

- FE gửi mô tả và hiển thị Top-1/Top-K.
- BE giữ REST contract cho FE và ghép candidate vào API combo-box generic.
- dbtservice chuyển context/protobuf và giữ cả matched/candidates.
- Material Matching Service chấm điểm lexical và quyết định thứ tự.
- SQL Server là nguồn dữ liệu VTHH thật.

## 2. Luồng auto-fill hàng loạt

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

## 4. Pipeline lexical đang chạy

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

## 5. Roadmap CDC + Kafka + semantic — chưa triển khai

### 5.0. Provisioning theo môi trường

```mermaid
flowchart LR
    subgraph NONPROD["Local / Dev / UAT — chưa có, phải dựng mới"]
        COMPOSE["Source-controlled infra config<br/>Docker Compose / deployment manifests"]
        KRAFT["Kafka KRaft<br/>broker + controller + persistent disk"]
        CONNECT["Kafka Connect<br/>SQL Server CDC / Debezium plugin"]
        TOPICS["Connect internal + raw + dirty<br/>retry + DLQ topics"]
        SECURITY["Listener + SASL/SSL + ACL<br/>environment secrets"]
        OBS["Broker / Connect / consumer<br/>metrics + alerts"]

        COMPOSE --> KRAFT
        COMPOSE --> CONNECT
        KRAFT --> TOPICS
        KRAFT --> SECURITY
        CONNECT --> TOPICS
        KRAFT --> OBS
        CONNECT --> OBS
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

    C1 --> RAW["Kafka raw CDC topics<br/>cluster riêng theo environment"]
    C2 --> RAW
    C3 --> RAW

    RAW --> NORM["Consumer group<br/>material-change-normalizer-v1"]
    NORM --> DIRTY["Compacted topic<br/>material-goods-dirty-v1"]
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
    FAN --> MID

    MID --> KEY["Dirty key<br/>sourceId|companyId|materialGoodsId"]
    KEY --> COAL["Debounce / coalesce"]
    COAL --> LOAD["Reload MaterialGoods + Unit + ConvertUnit<br/>từ source DB"]
    LOAD --> ACTIVE{"Còn active?"}
    ACTIVE -->|Có| UPSERT["Embedding + upsert document"]
    ACTIVE -->|Không| DELETE["Delete document"]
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
    Q --> EMBQ["Query Embedding"]
    EMBQ --> SEM["Vector kNN Retrieval"]
    IDX2[("Search / Vector Index")] --> SEM
    LEX --> HCU["Hybrid Candidate Union"]
    SEM --> HCU
    HCU --> ATTR["Attribute Validation"]
    ATTR --> RR["Optional Cross-Encoder Rerank"]
    RR --> HTK["Top-1 + Top-K"]
```

Các node trong mục 5 chưa phải dependency runtime hiện tại. Search/vector engine và embedding model vẫn cần benchmark trước khi chốt production. Kafka cluster có sẵn chỉ ở production; local/dev/UAT Kafka, Kafka Connect và CDC connector đều là deliverable phải dựng mới trong Phase 2.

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
