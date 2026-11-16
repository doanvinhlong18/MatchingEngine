# Kế hoạch tổng quan: Raw VTHH → Labeling có QA → Semi-supervised Mapping → Python Serving

Ngày thiết kế: **16/10/2026**. Trạng thái: **kiến trúc đề xuất, chưa triển khai**.

Tài liệu chốt luồng xử lý, kiến trúc từng tầng, công nghệ và thứ tự triển khai. Sơ đồ block tổng thể đã xuất PNG/SVG, không cần Mermaid để xem; các sơ đồ chi tiết vẫn có Mermaid source. Đề cương học thuật và audit LEMONADE nằm ở `weakly-supervised-entity-matching-research-proposal.md`.

## 1. Mục tiêu và quyết định thiết kế

### 1.1 Mục tiêu

Từ **một list VTHH chưa có nhãn**, xây hệ thống tạo nhãn có bằng chứng, kiểm soát chất lượng và human-in-the-loop; dùng gold nhỏ, silver và dữ liệu chưa nhãn để học model mapping; tự phục vụ inference bằng Python thay TEI.

Đầu ra không chỉ là checkpoint model mà gồm:

- Dataset có version, nhãn/provenance, báo cáo QA và bộ test độc lập.
- Pipeline training tái lập được và báo cáo baseline/ablation.
- Python inference service, contract nối hệ thống hiện có và cơ chế rollback.

### 1.2 Những giới hạn phải giữ

- Một list cho phép single-table ER/deduplication và synthetic views; không tự trở thành hai nguồn độc lập.
- Chưa có catalog thật thì chưa chứng minh mapping vào danh mục doanh nghiệp. Khi có catalog, bổ sung một source và annotation theo policy.
- `match`, `non_match`, `unknown` là ba kết quả nhãn. Candidate chưa được chọn không mặc định negative.
- Chốt identity level: SKU khác product family; identity matching khác business mapping theo doanh nghiệp.
- `no_accepted_candidate` là quyết định của model, không phải bằng chứng catalog-wide absence.
- Không dùng test gold để chỉnh rules, prompts, threshold, checkpoint hoặc pseudo-label prior.

### 1.3 Quyết định MVP

| Vấn đề | Chọn cho MVP | Vì sao |
|---|---|---|
| Retrieval | Giữ Elasticsearch, frozen multilingual encoder | Tái sử dụng hạ tầng; tập trung vào chất lượng nhãn/matcher |
| Model được huấn luyện | Pair matcher đa ngôn ngữ, sigmoid từng cặp | Không buộc chỉ một positive trong candidate group |
| Embedding serving | Python/Sentence Transformers, không TEI trong target runtime | Tách inference framework khỏi encoder/model |
| Label review | Streamlit nội bộ gọi FastAPI | UI nhanh, business rules và phân quyền tập trung ở backend |
| Metadata/review | PostgreSQL + SQLAlchemy + Alembic | Transaction, revision và nhiều reviewers |
| Dataset/artifact | Local volume + JSONL/Parquet + manifest/hash | Dễ kiểm tra/tái lập; object storage chỉ khi cần |
| Training | PyTorch + Transformers, teacher–student là thí nghiệm | Chủ động gold/weak/unlabeled losses và QA mask |
| Experiment tracking | MLflow local/self-hosted | Lưu params, metrics, checkpoint và lineage |
| Chạy pipeline | Python CLI/Typer, job theo từng stage | Chưa cần Airflow, Kubernetes, Celery hoặc Kafka mới |

Đây là lựa chọn kiến trúc, không phải danh sách dependency đã cài. Version Python/thư viện phải được khóa sau compatibility smoke test; không chọn theo tên “latest”.

## 2. Kiến trúc tổng thể

Ba khối có vòng đời độc lập: **Data & Label Factory**, **Offline Learning**, **Online Serving**.

### Sơ đồ block từng tầng, công nghệ và đầu ra

![Kiến trúc 10 tầng Entity Matching: Data và Label Factory, Offline Learning, Online Serving, cùng vòng feedback qua QA](images/entity-matching-layer-blocks.png)

- Mỗi block ghi **nhiệm vụ → công nghệ → đầu ra**, đọc theo mũi tên từ L0 đến L9.
- Đường nét đứt màu cam đưa feedback về **L4 review/QA**, không tự train lại hoặc sửa nhãn gold.
- Bản vector phóng to không vỡ: [entity-matching-layer-blocks.svg](images/entity-matching-layer-blocks.svg).
- Tạo lại ảnh bằng `python docs/generate_entity_matching_blocks.py` từ repository root; generator cần Pillow và font Segoe UI hoặc DejaVu Sans.

<details>
<summary>Mermaid source của luồng tổng thể</summary>

```mermaid
flowchart TD
    RAW["L0 - Raw data / immutable files"] --> PREP["L1 - Profile / normalize / extract"]
    PREP --> CAND["L2 - Candidate pairs / Elasticsearch"]
    CAND --> WEAK["L3 - Weak labels / validated augmentation"]
    WEAK --> QA["L4 - Human review / quality audit"]
    QA --> SNAP["L5 - Versioned dataset snapshots"]
    SNAP --> TRAIN["L6 - Offline semi-supervised training"]
    TRAIN --> EVAL["L7 - Evaluation / promotion / MLflow"]
    EVAL --> SERVE["L8 - Python inference service"]
    SERVE --> FB["L9 - Feedback / drift / error analysis"]
    FB -->|"train-scope evidence, qua review"| QA
    POLICY["Identity policy / domain config / versions"] -.-> PREP
    POLICY -.-> WEAK
    POLICY -.-> QA
    POLICY -.-> EVAL
    TEST["Gold test độc lập / evaluator"] --> EVAL
```

</details>

<details>
<summary>Bảng tra cứu tầng và công nghệ</summary>

| Tầng | Trách nhiệm | Công nghệ chính | Đầu ra |
|---|---|---|---|
| L0 | Nhận dữ liệu, kiểm tra quyền dùng, giữ raw | Python CLI, CSV/JSONL/XLSX readers, SHA-256 | Raw snapshot + ingest manifest |
| L1 | Profile, normalize, extract, nhóm lineage/split | pandas, Pydantic, regex/domain config | Canonical entities + quality report |
| L2 | Tìm các cặp đáng xét | Elasticsearch BM25/vector, Sentence Transformers | Candidate groups + retrieval evidence |
| L3 | Đề xuất nhãn, sinh/kiểm tra augmentation | Python LFs, LLM adapter, validator; Snorkel tùy chọn | Evidence + weak proposals + synthetic lineage |
| L4 | Review, adjudication, audit | Streamlit, FastAPI, PostgreSQL | Verified labels + QA report |
| L5 | Khóa dữ liệu theo run | JSONL/Parquet, PyArrow, manifest/hash | Gold/Silver/Unlabeled snapshots |
| L6 | Warm-start và bán giám sát | PyTorch, Transformers, EMA teacher, MLflow | Candidate model artifact |
| L7 | So baseline, kiểm tra release | scikit-learn, pandas, pytest, MLflow | Evaluation report + promotion decision |
| L8 | Embed, score pairs, tích hợp | FastAPI, Uvicorn, Sentence Transformers/PyTorch | Versioned inference API |
| L9 | Thu feedback và phát hiện lỗi | Java logs/Micrometer, Python logs, PostgreSQL | Review tasks, drift/error reports |

</details>

## 3. L0 — Raw data và ingestion

```mermaid
flowchart LR
    SRC["List VTHH: CSV / JSONL / XLSX"] --> IMPORT["Python CLI - import"]
    IMPORT --> CHECK["Schema / quyền dùng / scope / checksum"]
    CHECK --> RAWSTORE["Immutable raw volume"]
    CHECK --> META["PostgreSQL - ingest metadata"]
    CHECK --> BAD["Quarantine + error report"]
```

**Công nghệ:** Python, pandas; Excel reader chỉ thêm khi input là XLSX; Pydantic cho ingest contract; filesystem local và PostgreSQL metadata.

**Input tối thiểu:** source ID, source row ID ổn định, tên VTHH, scope/tenant nếu có. Brand/model/unit/quantity/description là optional, không tự coi missing fields là quan sát được.

**Việc làm:**

- Giữ nguyên raw text; không ghi đè file nguồn khi normalize.
- ID là ID bản ghi, không phải nhãn canonical identity; dùng raw description làm key sẽ gộp nhầm các dòng trùng tên.
- Lưu file hash, import time, schema version, số dòng, nguồn/quyền sử dụng và lỗi parse.
- Dòng lỗi đưa quarantine với reason codes, không âm thầm bỏ.
- Hạn chế xuất dữ liệu tenant; không gửi raw sang LLM bên ngoài trước khi được cho phép.

**Gate:** nhập lại cùng input tạo kết quả idempotent; không mất dòng/ID; xác định được input nào tạo mỗi snapshot. Không kết luận chất lượng match ở tầng này.

## 4. L1 — Profiling, chuẩn hóa và trích thuộc tính

```mermaid
flowchart LR
    RAW["Raw records"] --> PROF["pandas - profile missingness / collisions"]
    RAW --> NORM["Python - Unicode / spacing / lexical keys"]
    NORM --> ATTR["Regex + domain rules - attributes"]
    ATTR --> CANON["Pydantic canonical entities"]
    CANON --> GROUP["Lineage / conservative groups / split plan"]
    PROF --> REPORT["Data quality report"]
```

**Công nghệ:** pandas, Pydantic, Python Unicode/regex, YAML/JSON domain config; pytest cho regression preprocessing.

**Việc làm:** giữ raw song song normalized views; tách lexical key không dấu khỏi representation ngữ nghĩa; trích model, brand, unit, pack size, màu và kích thước khi có evidence.

Mỗi attribute lưu `value`, source span, extractor version và `observed/derived/missing/ambiguous`. Quy đổi `1kg` và `1000g` chỉ khi cùng đại lượng/quy cách theo policy; không đổi pack thành unit tùy tiện.

Profile normalization collisions, duplicates, numeric tokens và missing identity keys. Cấu hình khác domain publication không được kế thừa mù quáng rules SKU.

**Gate:** không mất identity keys vì normalize; có report collisions/missingness; parent/split assignment tồn tại trước khi sinh augmentation. Unknown identity groups dùng grouping heuristic và audit, không gọi là gold clusters.

## 5. L2 — Candidate generation

```mermaid
flowchart LR
    ENT["Canonical entities - cùng scope/split"] --> LEX["Elasticsearch BM25"]
    ENT --> EMB["Frozen encoder - Python"]
    EMB --> VEC["Elasticsearch vector search"]
    LEX --> UNION["Union / RRF / pair deduplication"]
    VEC --> UNION
    UNION --> POOL["Candidate groups + per-channel ranks"]
    POOL --> SAMPLE["Random / hard / ambiguous audit samples"]
```

**Công nghệ:** Elasticsearch đã có; Sentence Transformers phục vụ frozen encoder bằng Python; Python cho union/RRF và pair keys. Mô hình embedding hiện tại trong source là multilingual E5 small; revision/dimension/prefix phải được kiểm chứng khi chuyển provider.

**Single-list:** mỗi record truy vấn cùng bảng, bỏ self-pairs; identity pairs có thể deduplicate vô hướng. Business mapping có hướng thì giữ left/right roles.

**Hai-source sau này:** invoice là query, catalog là target; ràng buộc tenant/catalog snapshot trước retrieval. Đối với training, candidate pool phải tuân thủ split regime, không retrieval test rồi mang nhãn/synthetic descendants vào train.

K là hyperparameter theo ngân sách review/recall, không chọn qua test. Lưu retrieval version, encoder revision, index snapshot, candidate IDs, rank/score từng kênh. Điểm retrieval không phải label hoặc calibrated probability.

**Gate:** có retrieval coverage trên development gold khi có; kiểm tra self-pair, duplicate, scope và lineage. Chỉ Top-K chưa đủ kết luận không có match trong toàn corpus.

## 6. L3 — Weak labeling và augmentation có kiểm soát

```mermaid
flowchart TD
    PAIRS["Candidate pairs"] --> LF["Python LFs - rules / conflicts / similarity"]
    LF --> AGG["Voting + abstain; label model tùy chọn"]
    AGG --> PROPOSAL["Weak proposals + evidence"]
    ANCHOR["Accepted positive anchors / train only"] --> GEN["Rule / LLM generator; ý tưởng LEMONADE"]
    GEN --> VALID["Identity / observability / schema validator"]
    VALID --> SYN["Accepted synthetic pairs + lineage"]
    VALID --> REJECT["Reject hoặc review / không ép nhãn"]
    PROPOSAL --> QA["L4 - Review / audit"]
    SYN --> QA
```

**Công nghệ:** Python LF engine và validator; rules/config được version; LLM provider adapter tùy chọn; Snorkel chỉ sau khi có voting baseline và đã kiểm tra phụ thuộc LF.

**Evidence tự nhiên:** exact identifiers có kiểm chứng, compatible attributes, numeric/model conflicts, lexical/embedding ranks. LF trả match/non-match/abstain; LF cùng encoder hoặc rule family không là bằng chứng độc lập.

**Augmentation:** đảo cụm, biến thể spacing/viết tắt có ngữ cảnh, quy đổi đơn vị hợp lệ, hoặc đổi identity key để tạo hard negatives. Chung parent không đủ bảo đảm positive; rút gọn làm mất thuộc tính phân biệt phải abstain.

**Vai trò LEMONADE:** tham khảo serialization, LLM-guided/counterfactual generation và training ideas. Không dùng nguyên training/evaluation script chưa audit; không coi prompt yêu cầu giữ identity là validator. Counterfactual negative phải xuất phát từ positive anchor đủ tin và thay đổi key thực sự quyết định identity.

LLM output đi qua JSON/schema validation, kiểm tra thay đổi thực tế, giữ parent IDs, prompt/model version và reason codes. Retry có giới hạn; lỗi sinh không biến thành label mặc định. Generator và validator tách kênh, không tuyên bố độc lập thống kê.

**Gate:** mọi proposal có evidence/lineage/version; samples không đủ bằng chứng giữ unknown. Silver chưa phải gold; độ tin cậy phải được đo ở L4.

## 7. L4 — Human review, adjudication và quality assurance

```mermaid
flowchart LR
    PROPOSE["Weak proposals / uncertainty / random audit"] --> API["FastAPI - task assignment / permissions"]
    API --> UI["Streamlit - reviewer UI"]
    UI --> REV["Review submissions - append-only"]
    REV --> DB["PostgreSQL - labels / revisions / evidence"]
    DB --> ADJ["Adjudication - bất đồng"]
    DB --> AUDIT["QA report - precision / coverage / CI"]
    ADJ --> EXPORT["Reviewed export candidates"]
    AUDIT --> EXPORT
```

**Công nghệ:** Streamlit forms cho UI nội bộ; FastAPI cho business rules/auth; PostgreSQL với SQLAlchemy/Alembic cho transactions/schema migrations; pandas/scikit-learn cho QA summaries. UI không ghi DB trực tiếp.

Reviewer thấy raw/normalized attributes, source evidence và candidate context; có thể ẩn model score để giảm anchoring bias. Hai người review độc lập phần mẫu được chọn; adjudicator giải quyết bất đồng, không ép chọn nếu thiếu bằng chứng.

Tách hai trục:

| Trục | Giá trị | Ý nghĩa |
|---|---|---|
| Pair judgment | match / non_match / unknown | Quan hệ thực thể |
| Workflow status | proposed / accepted_weak / needs_review / verified / rejected | Trạng thái xử lý proposal |

`verified + unknown` hợp lệ: con người xác nhận chưa đủ thông tin. `rejected` là từ chối proposal, không mặc định pair non-match.

**Cơ chế QA bắt buộc:**

1. Queue uncertainty/disagreement để tiết kiệm annotation, đồng thời random/stratified audit trên accepted labels để ước lượng chất lượng tổng.
2. Audit positive/negative, natural/synthetic, LF family và augmentation operator riêng; report prevalence và coverage.
3. Oversample strata phải giữ sampling probabilities/weights; accuracy trên review queue không đại diện toàn silver.
4. Lưu reviewer, timestamps, identity policy, evidence, label revision và adjudication. Optimistic locking/transactions ngăn ghi đè review của người khác.
5. Phân quyền train/development review và test evaluator; test không xuất hiện trong queue tối ưu pipeline. Snapshot exporter không được tự lấy gold test vào train.
6. Nhãn từ LLM hoặc feedback chưa xác minh vẫn là weak evidence, không tự nâng thành human gold.

**Gate:** protocol annotation rõ, audit có CI và provenance đầy đủ. Target precision/coverage chốt theo mức lỗi chấp nhận được trước release, không mặc định điểm model 0.95 tương ứng precision 95%.

## 8. L5 — Dataset snapshots và chống leakage

```mermaid
flowchart LR
    DB["PostgreSQL label revisions / entities"] --> BUILD["Python snapshot exporter"]
    SPLIT["Frozen split + lineage assignments"] --> BUILD
    BUILD --> CHECK["IDs / schema / scope / leakage invariants"]
    CHECK --> TRAIN["G_train / S_train / U_train"]
    CHECK --> VALID["G_valid - selection only"]
    CHECK --> TEST["G_test - evaluator access"]
    CHECK --> MAN["Manifest + hashes + QA report"]
```

**Công nghệ:** JSONL để inspect/annotation; Parquet/PyArrow để batch training; filesystem volume cho MVP; Python exporters và pytest cho invariants. PostgreSQL chứa metadata/revisions, không cần nhét toàn tensor/artifact lớn vào DB.

Snapshot đề xuất; đây là layout tương lai, chưa tạo dataset thật:

```text
data/snapshots/<dataset_version>/
  manifest.json
  entities.parquet
  candidate_groups.jsonl
  pair_evidence.parquet
  augmentation.jsonl
  split_assignments.jsonl
  train/gold.parquet
  train/silver.parquet
  train/unlabeled.parquet
  valid/gold.parquet
  test/gold.parquet
  reports/quality.json
  reports/leakage.json
```

| Pool | Nội dung | Được dùng làm gì? |
|---|---|---|
| G_train | Human-verified match/non-match | Supervised loss |
| S_train | Accepted weak/synthetic labels + reliability weights | Weak loss; không xem là ground truth |
| U_train | Pairs chưa đủ label, gồm human unknown khi phù hợp | Unlabeled loss có acceptance mask |
| G_valid | Nhãn development độc lập | Chọn hyperparameters/threshold trong low-label setting |
| G_test | Gold test độc lập | Evaluation cuối; không training/selection |

Trong một run, một pair không đồng thời thuộc G/S/U; verified gold supersedes silver, unknown không đi vào binary supervised loss. Mọi pair giữ left/right IDs, scope, source, label provenance và dataset version.

**Split policy:** assign natural parent/identity groups trước augmentation, descendants cùng split. Với hai nguồn, group cả left và right identity; với identity chưa biết dùng conservative grouping và audit residual leakage. Phát hiện leakage làm snapshot không hợp lệ; sửa bằng version/protocol mới, không âm thầm chuyển test vào train.

Manifest khóa source checksums, normalization/extraction, domain policy, candidate generation, label/augmentation versions, gold budget, split regime và seed. Report official benchmark split riêng với entity-disjoint split; transductive khác inductive.

**Gate:** không train/test identity/lineage leakage đã biết; không orphan IDs; raw/catalog/model versions truy vết được; train loader không đọc test paths. Test labels có ACL riêng, không chỉ dựa vào tên thư mục.

## 9. L6 — Training bán giám sát

```mermaid
flowchart TD
    DATA["Frozen G_train / S_train / U_train"] --> LOAD["PyTorch loaders + sampling policy"]
    LOAD --> WARM["Supervised warm-start - gold + controlled silver"]
    WARM --> STUDENT["Trainable multilingual pair matcher"]
    STUDENT -->|"EMA weights"| TEACHER["Teacher - no gradient targets"]
    TEACHER --> TARGET["Pseudo targets + QA/consistency mask"]
    TARGET --> LOSS["Gold + weak + unlabeled losses"]
    STUDENT --> LOSS
    LOSS -->|"gradient update"| STUDENT
    STUDENT --> TRACK["MLflow - run / metrics / checkpoints"]
```

**Công nghệ:** PyTorch + Hugging Face Transformers cho pair classifier; Sentence Transformers cho frozen retrieval encoder; MLflow tracking; configs JSON/YAML và reproducible seeds. Teacher–student/EMA là hướng thử nghiệm dựa trên Mean Teacher, không phải kết quả đã chứng minh cho VTHH.

**Backbone:** chọn một multilingual transformer phù hợp GPU, ví dụ so `distilbert-base-multilingual-cased` với `xlm-roberta-base` ở development stage; đây là candidates, chưa chốt hoặc tải model. Lưu exact revision/tokenizer và serialization; benchmark tiếng Việt trước promotion.

Model nhận query/candidate được serialize cùng policy, trả logit/sigmoid cho từng cặp. Không softmax buộc duy nhất một positive trong cả group.

```text
L_total = L_gold(G_train)
        + alpha * L_weak(S_train, reliability_weights)
        + beta  * L_unlabeled(U_train, teacher_targets, acceptance_mask)
```

- Warm-start trước; EMA teacher chỉ dùng detached targets, không backpropagate qua teacher.
- Weak labels có weights và class balancing đã công bố; weights chưa calibrated thì không gọi xác suất đúng.
- Unlabeled views phải hợp lệ với identity policy; mask khi thiếu thông tin/xung đột. Không ép mọi unknown thành negative hoặc pseudo-positive.
- Confidence threshold là hyperparameter development, không chứng minh nhãn đúng; kết hợp quality policy, không thay QA bằng self-confidence.
- Update label dataset tạo snapshot/run mới; teacher không tự sửa nhãn gold hay test.
- Không có accepted samples thì bỏ loss tương ứng an toàn, không chia 0/NaN. Không đủ gold/silver seed thì chưa bật self-training hàng loạt.

**Gate:** training finite, có baseline và provenance; checkpoint model/tokenizer/config đồng bộ; observed gains phải tách tác dụng silver khỏi unlabeled loss. Chỉ train silver rồi chấm không đủ chứng minh lợi ích bán giám sát.

## 10. L7 — Evaluation, model registry và promotion

```mermaid
flowchart LR
    MODEL["Candidate checkpoint"] --> DEV["Development evaluation / threshold selection"]
    DEV --> LOCK["Freeze recipe + threshold + artifact"]
    LOCK --> TEST["Independent held-out evaluation"]
    TEST --> GATE["Quality / latency / compatibility gates"]
    GATE -->|"pass + approval"| REG["MLflow + approved artifact manifest"]
    GATE -->|"fail"| HOLD["Hold / report failure; không tune chính test"]
    REG --> DEPLOY["Deploy version / rollback pointer"]
```

**Công nghệ:** scikit-learn/pandas cho metrics, Python grouped bootstrap cho CI, pytest cho contract/regression tests, MLflow cho tracking/model versions. Registry chỉ lưu version chưa đủ tạo release process: approval/gates phải được triển khai rõ.

**Baseline bắt buộc:**

- BM25/fuzzy; pretrained embedding; hybrid retrieval.
- Cùng student: gold-only; gold+silver; gold+unlabeled; full gold+silver+unlabeled.
- Generic augmentation versus validator-controlled augmentation, cùng số samples/class ratio/backbone.
- ZeroER/Sudowoodo hoặc LEMONADE sau audit là nghiên cứu mở rộng, không chặn labeling MVP.

**Metrics:** retrieval hit/Recall@K, pair P/R/F1, MRR@K trên queries có match, silver precision/coverage, review rate/risk–coverage, inference p50/p95 và annotation/LLM cost. No-match chỉ chấm khi gold có catalog-wide evidence đủ; không dùng retrieval miss làm negative.

Matched candidate pools để so matcher và full retrieval evaluation phải báo riêng. Với nhiều relevant targets, hit@K khác Recall@K; incomplete annotations chỉ hỗ trợ recall trên known positives. Natural gold và synthetic benchmark tách biệt.

MVP 3 seeds khi tài nguyên cho phép; CI theo query/identity groups, không bootstrap các synthetic descendants như samples độc lập. Kế hoạch này mặc định low-label có G_train/G_valid; nếu báo zero-label phải dùng protocol khác không đọc gold development.

Artifact manifest cần model/tokenizer hashes, serialization/domain policy, dataset/run ID, label budget, encoder revision/dimension/prefix, matcher score semantics, threshold policy, metrics, environment lock và deployment image digest.

**Gate:** không leakage; không test tuning; natural validation cải thiện theo tiêu chí đã chốt; latency/resource phù hợp; contract/circuit fallback pass. Test fail sau khi freeze được ghi nhận; muốn phát triển tiếp dùng development data và đánh giá tương lai bằng protocol/test chưa bị tune.

## 11. L8 — Python inference service và thay TEI

```mermaid
flowchart LR
    CLIENT["BE / dbtservice"] --> GRPC["Java matching service - gRPC / tenant"]
    GRPC --> EMB["Python embedding API - frozen encoder"]
    EMB --> GRPC
    GRPC --> ES["Elasticsearch - lexical / vector candidates"]
    ES --> GRPC
    GRPC --> SCORE["Python pair scoring API - trained matcher"]
    SCORE --> GRPC
    GRPC --> OUT["Ranked results / needs review"]
    ART["Approved artifacts + versions"] --> EMB
    ART --> SCORE
```

**Công nghệ:** FastAPI + Uvicorn, Pydantic request/response, Sentence Transformers cho embedding, PyTorch/Transformers cho pair matcher; Docker Compose cho local deployment. Training job chạy process riêng, không trong inference request.

MVP có thể một Python inference process với hai model components; chỉ tách embedding/matcher thành hai services nếu throughput/GPU isolation yêu cầu. Model được load qua startup/lifespan, không reload mỗi request; readiness sau load/validation/warm-up.

### 11.1 API contract đề xuất

| Endpoint | Input/Output chính | Bất biến |
|---|---|---|
| `GET /health/live` | Process status | Không đánh đồng liveness với model readiness |
| `GET /health/ready` | Model/artifact readiness | Chỉ pass khi models sẵn sàng |
| `GET /model-info` | Revisions, hashes, vector dimension, task/prefix, score semantics | Java/index compatibility check |
| `POST /embed` | IDs + texts + query/document role → vectors + encoder version | Giữ thứ tự/ID, hữu hạn, đúng dimension |
| `POST /score-pairs` | Pair/query/candidate IDs + serialized records → logits/scores + matcher version | Không softmax one-positive; score không mặc định calibrated |

Record IDs là bắt buộc, không map response theo raw text. Request có batch limit, timeout, validation và trace ID. Tenant/corpus filtering phải diễn ra trước retrieval; scope metadata không tự bảo vệ dữ liệu nếu adapter không enforce.

Service trả scores; Java orchestration áp dụng decision policy đã version, attribute veto và response shape hiện có. Không tự biến `UNMATCHED` hiện tại thành catalog-wide absence.

### 11.2 Migration từ hệ thống hiện tại

Source hiện tại ở `application-dev.yml` cấu hình TEI embedding/reranker. Các interface `EmbeddingProvider` và `RerankerClient` là điểm nối, nhưng chưa có Python adapters cho contract mới.

1. Serve frozen encoder bằng Python; parity test với encoder hiện tại: tokenizer/prefix/normalization/truncation, vector dimension, tolerance và retrieval ranking.
2. Thêm `PythonEmbeddingProvider` và pair-matcher client/adapter theo contract đã khóa; không chỉ đổi base URL vì DTO/API mới khác TEI.
3. Mapping pair scores vào existing rerank/orchestration flow sau contract tests. Model trained mới không cần giống score reranker cũ; phải đánh giá chất lượng riêng.
4. Shadow requests chỉ trong scope được phép, đo latency/failure/quality, không rollout từ vài ví dụ local.
5. Switch bằng feature flag/provider selection; giữ artifact/config cũ để rollback. Target runtime không còn phụ thuộc TEI; TEI có thể giữ tạm để parity/baseline migration.

Nếu đổi/fine-tune embedding encoder, regenerate vectors/reindex và switch index alias có kiểm soát; cùng dimension vẫn có thể khác vector space. Chỉ đổi pair matcher khi encoder cố định không yêu cầu re-embed catalog vì thay matcher.

**Gate:** health/timeout/batch/response IDs/version checks pass; fallback được kiểm chứng; không mix encoder mới với vectors cũ. Giữ chính sách fallback Java hiện có đến khi thiết kế mới được duyệt, không âm thầm auto-map khi Python lỗi.

## 12. L9 — Feedback, drift và vòng cải thiện

```mermaid
flowchart LR
    USE["Serving / user selection"] --> EVENTS["Exposure + feedback + model versions"]
    EVENTS --> STORE["Restricted logs / PostgreSQL metadata"]
    STORE --> MON["Error / drift / quality analysis"]
    MON --> QUEUE["Train-scope review tasks"]
    QUEUE --> QA["Human verification + QA"]
    QA --> NEXT["New dataset snapshot / new training run"]
```

**Công nghệ:** Java/Micrometer và structured logs hiện có, Python structured logging, PostgreSQL cho feedback/review metadata; Prometheus/Grafana chỉ bổ sung nếu cần monitoring vận hành lâu dài.

Log exposure ID, presented candidate IDs/ranks, selected ID, model/encoder/index versions và latency/failure reasons. Không ghi raw tenant data vô hạn vào logs; retention/redaction/permissions phải được cấu hình.

User chọn một mã là evidence nghiệp vụ, chưa chắc identity gold. Những candidate không chọn không tự negative. Feedback được review trước khi đưa vào G_train; không online self-train theo từng click.

Monitor missingness, conflict rate, no-accepted-candidate rate và shift nguồn dữ liệu; distribution shift không tự chứng minh model accuracy giảm. QA samples định kỳ mới hỗ trợ kết luận chất lượng. Không tái sử dụng held-out test feedback để tune cùng test.

**Gate:** events deduplicate/truy vết, không mất scope/version; loop tạo snapshot mới thay vì sửa checkpoint đang serve.

## 13. Deployment MVP và ranh giới tài nguyên

```mermaid
flowchart TD
    REVIEWER["Reviewer browser"] --> UI["Streamlit UI"]
    UI --> ADMIN["FastAPI labeling/admin - internal auth"]
    ADMIN --> PG["PostgreSQL - label/review/job metadata"]
    ADMIN --> QUEUE["Pending job records"]
    QUEUE --> WORK["Python CLI/worker - explicit execution"]
    WORK --> FILES["Shared volume - raw / snapshots / artifacts"]
    WORK --> ES["Elasticsearch"]
    WORK --> LLM["Optional approved LLM endpoint"]
    FILES --> TRAIN["Offline training process - GPU if available"]
    TRAIN --> MLF["MLflow tracking + artifact references"]
    TRAIN --> FILES
    FILES --> INF["FastAPI inference - reserved resources"]
    JAVA["Java/gRPC service"] --> INF
    JAVA --> ES
```

**Đề xuất local:** Docker Compose cho PostgreSQL, Elasticsearch, admin API, Streamlit và inference; MLflow có thể process/container riêng; training là job chủ động. Không đưa pipeline dài vào FastAPI BackgroundTasks như một durable queue.

Job records có pending/running/succeeded/failed, idempotency key, lease/heartbeat và output manifest; MVP có thể chạy CLI thủ công thay scheduler. Muốn UI submit job tự chạy phải triển khai worker/claim/retry, không chỉ lưu status rồi coi là có orchestration.

Một GPU dùng cho cả train/serve cần lịch chạy và resource gate; không mặc định chạy song song không ảnh hưởng latency. CPU demo có thể dùng model nhỏ, nhưng SLA phải đo trên hardware đích.

MLflow metadata có thể dùng DB/schema riêng trên cùng PostgreSQL instance, artifacts trên volume; không chia sẻ tùy tiện label tables. Model registry không thay ACL/gold isolation. Backup cả DB và snapshot/artifact manifests.

Chưa cần: Kubernetes, microservice mỗi stage, message broker mới, vector DB mới hoặc enterprise annotation platform. Kafka/CDC hiện có có thể tiếp tục đồng bộ catalog production, không là điều kiện bắt buộc để làm nhãn từ một list.

## 14. Cấu trúc code đề xuất

Đây là layout dự kiến, chưa scaffold:

```text
python/
  pyproject.toml
  dependency lock file
  src/entity_matching/
    ingestion/
    preprocessing/
    retrieval/
    labeling/
    augmentation/
    quality/
    datasets/
    training/
    evaluation/
    serving/
    storage/
    cli.py
  apps/
    labeling_api/
    review_ui/
    inference_api/
  configs/
    domains/
    experiments/
    serving/
  tests/
    unit/
    integration/
    contracts/
  migrations/
```

Domain policy/rules không hard-code trong training/API. Training và inference dùng cùng serialization/tokenizer contract. Shared config có schema/version; secret và raw data không commit vào repo. Java adapters bổ sung trong Java source hiện có ở giai đoạn integration, không đổi toàn bộ stack Java sang Python.

## 15. Lộ trình triển khai và đầu ra từng giai đoạn

Kế hoạch triển khai chi tiết phần raw/preprocessing và candidate handoff (L0–L2): [Phase 01 — Data processing implementation plan](phase-01-data-processing-implementation-plan.md).

| Giai đoạn | Công việc | Deliverable / điều kiện chuyển bước |
|---|---|---|
| P0 - Chốt task | Sample input được phép, identity level, tenant scope, budget reviewers/GPU/LLM | Data contract + annotation guideline; biết có/không catalog thật |
| P1 - Raw/preprocess | Import, profile, extract, IDs, lineage/split plan | Reproducible entities + report; không mất identity evidence |
| P2 - Labeling MVP | Candidate retrieval, LFs, basic review UI, revisions, random audit | Có gold nhỏ/silver/unlabeled và QA đo được; chưa cần LLM hàng loạt |
| P3 - Controlled augmentation | Rule-first, optional LLM/LEMONADE ideas, validator, lineage | Dataset snapshot khóa; silver quality–coverage vượt baseline nếu có |
| P4 - Training baseline | Frozen encoder + pair matcher; gold-only/gold+silver | Reproducible checkpoint và development metrics |
| P5 - Semi-supervised | Teacher–student + unlabeled loss + ablations | Chứng minh lợi ích unlabeled, không chỉ thêm synthetic samples |
| P6 - Evaluation/release | Natural gold, public benchmark, CI, cost/latency, frozen test | Approved artifact/policy; ghi cả kết quả âm |
| P7 - Python integration | Embed/score APIs, Java adapters, parity/shadow/fallback | Chuyển provider có rollback, TEI không bắt buộc trong target runtime |
| P8 - Feedback loop | Exposure/version logs, review, drift reports | Snapshot/run mới có kiểm soát, không click-to-train tự động |

**MVP tối thiểu để chứng minh hướng đi:** P0–P4 + một Python score API chạy offline/demo; chưa cần rollout production hay mọi biến thể nghiên cứu. P5 mới là phần kiểm chứng bán giám sát; P7 là phần tích hợp serving.

### Definition of done

- Import lại cùng raw/config tạo cùng lineage/snapshot có kiểm tra hash.
- Mỗi nhãn truy vết được evidence/revision; QA không chỉ đo trên mẫu dễ.
- Parent/identity split invariants và test isolation được kiểm tra.
- Có gold-only, gold+silver và full semi-supervised comparisons trên natural gold độc lập.
- Model/tokenizer/domain policy/encoder/index versions tương thích và có artifact rollback.
- API có IDs, limits, readiness, timeout/fallback tests; đo latency trên hardware đã khai báo.

### Tiêu chí dừng hoặc thu hẹp

- Không có positives đáng tin: không nới threshold để giả tạo silver; annotate seed nhỏ hoặc ưu tiên SSL/public benchmark.
- Không có catalog/gold thật: chỉ kết luận deduplication/pilot, không claim production mapping.
- Validator chỉ giảm coverage mà không cải thiện quality frontier: ghi nhận giả thuyết chưa được hỗ trợ.
- Lợi ích mất khi khớp samples/backbone/budget: không nhận là đóng góp phương pháp.
- Chưa có lợi ích semi-supervised: giữ gold+silver baseline, không thêm hệ thống phức tạp để che kết quả.

## 16. Vai trò kế thừa và phần cần xây mới

| Thành phần | Kế thừa | Xây mới/điều chỉnh |
|---|---|---|
| Java/gRPC, tenant routing | Giữ codebase hiện có | Adapters/feature flags/contract tests cho Python |
| Elasticsearch/hybrid | Giữ retrieval infrastructure | Research candidate exports, versions/scope, reindex nếu đổi encoder |
| TEI | Baseline/parity tạm trong migration | Python embedding + trained matcher serving |
| LEMONADE | Ý tưởng augmentation/transfer, tham khảo serialization | Validator/QA riêng; audit trước tái lập training |
| Dataset hiện có | Synthetic smoke/regression benchmark | Natural gold, immutable G/S/U snapshots, leakage audit |
| Feedback | Tận dụng contract/exposure khi phù hợp | Verified-label pipeline, append-only revisions, QA/permissions |

**Trọng tâm đề tài:** chất lượng nhãn và cách tận dụng gold nhỏ + silver + unlabeled cho model mapping. Python service là phần triển khai/ứng dụng, không tự là novelty khoa học. Schema/pipeline tổng thể cũng không mặc định là đóng góp mới.

## 17. Nguồn kỹ thuật và bằng chứng hiện trạng

Các công nghệ ở trên là lựa chọn đề xuất; nguồn chính thức dùng đối chiếu vai trò/API, không chứng minh toàn stack đã được tích hợp. URLs dạng code phục vụ truy vết, version thư viện sẽ khóa khi triển khai.

| Nguồn | Vai trò tham khảo |
|---|---|
| FastAPI lifespan: `https://fastapi.tiangolo.com/advanced/events/` | Load/release model ở startup/shutdown |
| Sentence Transformers: `https://www.sbert.net/examples/sentence_transformer/applications/retrieve_rerank/README.html` | Bi-encoder retrieval và cross-encoder scoring |
| Cross-encoder training: `https://www.sbert.net/docs/cross_encoder/training_overview.html` | Training pair matcher, không nhầm với embedding API |
| Mean Teacher: `https://arxiv.org/abs/1703.01780` | EMA teacher/consistency; cần kiểm chứng lại cho EM |
| Snorkel LabelModel: `https://snorkel.readthedocs.io/en/master/packages/_autosummary/labeling/snorkel.labeling.model.label_model.LabelModel.html` | Aggregation LF tùy chọn, không thay gold audit |
| MLflow tracking: `https://mlflow.org/docs/latest/ml/tracking/` | Run metrics/parameters/artifacts |
| MLflow registry: `https://mlflow.org/docs/latest/ml/model-registry/` | Model versions và alias/release references |
| SQLAlchemy versioning: `https://docs.sqlalchemy.org/en/20/orm/versioning.html` | Concurrency checks cho label/review updates; không áp dụng mù quáng bulk updates |
| Streamlit forms: `https://docs.streamlit.io/develop/concepts/architecture/forms` | Internal annotation UI submit flow |
| Arrow/Parquet: `https://arrow.apache.org/docs/python/parquet.html` | Batch datasets/snapshots |
| LEMONADE: `https://github.com/lemonade3576/lemonade_kbs25` | Augmentation/training ideas; audit trong đề cương nghiên cứu |

**Local evidence đã đối chiếu:** `src/main/resources/config/application-dev.yml`, `src/main/java/vn/softdreams/materialmatchingservice/search/EmbeddingProvider.java`, `src/main/java/vn/softdreams/materialmatchingservice/search/RerankerClient.java`, `src/main/proto/material_matching.proto`, `benchmark/datasets/v1/README.md` và `weakly-supervised-entity-matching-research-proposal.md`.

Tài liệu này không thay đổi runtime, không tạo dữ liệu/nhãn thật, chưa chạy training và không khẳng định đã đạt gate nào.
