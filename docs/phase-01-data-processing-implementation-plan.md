# Phase 01 — Kế hoạch xây dựng pipeline xử lý dữ liệu VTHH

Ngày lập: **17/10/2026**. Trạng thái: **kế hoạch, chưa triển khai Python data pipeline**.

Kiến trúc tổng thể: `entity-matching-end-to-end-architecture-plan.md`. Phase này biến raw VTHH thành dữ liệu có schema, provenance, thuộc tính và split/lineage để bàn giao cho hệ thống làm nhãn. Không lấy synthetic benchmark hiện có làm ground truth.

## 1. Phạm vi và đầu ra

Chia hai milestone để không kéo hạ tầng model vào quá sớm:

| Milestone | Phạm vi | Deliverable | Dependency |
|---|---|---|---|
| M1 — Data foundation | L0 + L1 | Raw manifest, canonical entities, quarantine, attributes, profiling, split plan và immutable snapshot | Python/CPU/local files |
| M2 — Labeling handoff | L2 + export contract | Candidate groups/pairs và retrieval evidence, nhãn để null | M1 pass; Elasticsearch cho lexical baseline; encoder Python chỉ khi bổ sung semantic retrieval |

**Chưa làm trong phase này:** tự gán positive/negative, LLM augmentation, Streamlit review UI, gold annotation workflow, Snorkel, training, MLflow registry, inference API, Java adapters hoặc thay TEI runtime.

PostgreSQL vẫn là hướng lưu review/revisions ở L4; M1 dùng manifests/file snapshots để không chặn xử lý dữ liệu vì chưa có labeling database. Không cần GPU/LLM/TEI cho M1 và lexical M2.

Đầu ra phải giữ từng bản ghi hóa đơn, không gộp 5.619 dòng thành 2.102 tên rồi mất provenance. Các tên giống nhau chỉ là duplicate/collision evidence, chưa phải cùng SKU hoặc nhãn match.

## 2. Bằng chứng dữ liệu hiện có

Đã kiểm tra read-only ngày 17/10/2026; chỉ in schema/counts, không in tên công ty, hóa đơn hay nội dung hàng hóa thật.

| Chỉ tiêu | Quan sát |
|---|---|
| Raw file | `benchmark/datasets/source/tax-material-goods-raw-2026-01-01_2026-08-19.json` |
| Format / kích thước | JSON array / 5.411.202 bytes |
| Số dòng | 5.619 |
| IDs không rỗng / IDs khác nhau | 5.619 / 5.619 |
| Description không rỗng | 5.619 |
| Tên raw khác nhau | 2.102 |
| Tên sau NFC + gộp whitespace | 2.102 |
| Tên sau case/accent folding thử nghiệm | 2.090; không phải số entities/identities thật |
| UnitName không rỗng / thiếu | 5.568 / 51 |
| MaterialGoodsID không rỗng | 0; chưa có mapping labels từ trường này |
| Scope trực tiếp trên dòng raw | Không có companyID/companyId/scope_id |
| Header file | `benchmark/datasets/source/tax-invoice-headers-2026-01-01_2026-08-19.json` |
| Header IDs / duplicate header keys | 1.774 / 0 |
| Join `row.saBillTaxID → header.id` | 5.619/5.619 dòng nối được header có companyID |
| Scope khác nhau sau join | 1; không in ID thật vào tài liệu |
| Mọi unordered pairs nếu brute-force | 15.783.771; không dùng làm candidate pool mặc định |

SHA-256 raw tại thời điểm khảo sát: `7f5ec6a97215ba6253d6897bd1a654a250bb1cc409890651c841bcdee8902781`.

Counts trên chỉ áp dụng cho input hash này. Folding thử nghiệm chưa phải normalization policy được duyệt; không suy 2.090 identities hoặc coi phần giảm là true duplicates. Header có thông tin nhạy cảm, chỉ whitelist trường cần cho scope/provenance.

## 3. Luồng phase và stack

```mermaid
flowchart TD
    RAW["JSON array VTHH + invoice headers"] --> CONTRACT["D0 - Config / schema / policy"]
    CONTRACT --> INGEST["D1 - Ingest / ID / scope / raw manifest"]
    INGEST --> PREP["D2 - Profile / normalized views"]
    PREP --> ATTR["D3 - Attributes + source evidence"]
    ATTR --> SPLIT["D4 - Conservative groups / split plan"]
    SPLIT --> EXPORT["D5 - Validate / publish immutable snapshot"]
    EXPORT --> M1["M1 - Data foundation accepted"]
    M1 --> RET["D6 - Lexical candidates; semantic tùy chọn"]
    RET --> HANDOFF["D7 - Unlabeled pairs / handoff checks"]
    HANDOFF --> M2["M2 - Ready for labeling phase"]
    INGEST --> QUAR["Quarantine + reason codes"]
    QUAR --> REPORT["Disposition / quality report"]
    PREP --> REPORT
    ATTR --> REPORT
```

| Việc | Công nghệ | Quyết định |
|---|---|---|
| Package / CLI | Python package + Typer, pyproject + dependency lock | Tách khỏi Java request path; chưa dựng API |
| Parse input | Python json cho JSON array hiện có; pandas cho profiling | MVP đúng một adapter nguồn; CSV/JSONL/XLSX thêm sau qua cùng contract |
| Schema | Pydantic với explicit types/validation | Tránh coercion che lỗi IDs, missing fields, invalid numeric values |
| Normalize / extract | Unicode NFC, regex, Decimal, versioned domain config | Không học rules từ test; giữ raw/evidence |
| Export | JSONL + Parquet/PyArrow + JSON manifest/hash | JSONL để inspect, Parquet cho phase training |
| Tests | pytest, fabricated fixtures + invariant checks | Không commit fixtures chứa raw tenant data |
| L2 baseline | Elasticsearch BM25 + Python pair dedup | Không yêu cầu embeddings trước khi lexical handoff pass |

Chưa chọn exact dependency versions trong tài liệu. D0 phải khóa compatible versions và kiểm tra trên môi trường chạy; không cài toàn stack L4–L8 chỉ để parse JSON.

## 4. Data contract và policy cần chốt trước code

### 4.1 Mapping nguồn

| Nguồn | Canonical field | Quy tắc |
|---|---|---|
| `row.id` | `source_row_id` | Nonempty string, không đổi case/cắt mất ký tự; duplicate keys không overwrite |
| Config source name | `source_id` | Versioned và ổn định, không suy từ file basename tùy tiện |
| `row.saBillTaxID` | restricted invoice provenance | Join header để lấy scope; không đưa invoice ID vào model text |
| `header.companyID` | `scope_id` hoặc pseudonymous scope key | Join many-to-one đã kiểm tra unique header ID; không default một tenant cho missing scope |
| `row.description` | `raw.name` | Giữ nguyên; null/non-string/blank có disposition rõ |
| `row.unitName` | `raw.unit_name` | Có thể null; không tự suy pack size từ transaction unit |
| `row.invoicedate` | restricted event provenance | Parse theo format/timezone được khai báo; không đưa vào identity mặc định |
| `row.quantity` | transaction context optional | Không mặc định là số lượng trong pack hoặc identity attribute |
| `row.materialGoodsID` | mapping evidence optional | Hiện toàn null; nếu sau này có giá trị vẫn cần xác minh trước coi gold |

`unitPrice`, `amount`, tax fields, contact/address, XML và thông tin accounting không đưa vào default model input. Raw vẫn giữ trong vùng restricted theo quyền dùng; curated outputs whitelist tối thiểu.

### 4.2 Invariants

- `entity_id` là record ID, không phải canonical entity identity. Đề xuất UUIDv5 trên namespace đã khóa + canonical encoding của `(source_id, scope_id, source_row_id)`.
- Source khác nhưng row ID giống không collision; cùng source/scope/row ID lặp gây validation issue, không silently overwrite.
- Nguồn tương lai thiếu native ID có thể dùng file hash + row position; chỉ ổn định trong cùng file snapshot, reorder file tạo IDs khác. Không dùng normalized name làm ID.
- Scope missing/ambiguous chặn đưa record vào candidate retrieval. Header key duplicate phải phát hiện trước join để không nhân dòng.
- Raw không sửa; `semantic_text` giữ dấu/model/decimal/unit; `lexical_key` là view phục vụ retrieval, không định nghĩa identity.
- Không có nhãn thì `label=null`, không mặc định `0`. Chưa có identity evidence thì `identity_id=null`.
- Runtime timestamps khác nhau không được làm thay content identity; reproducibility kiểm tra content/config hashes, không bắt bytes log/Parquet phải giống nếu metadata phụ thuộc runtime.

### 4.3 Chính sách xử lý lỗi

| Tình huống | Hành động |
|---|---|
| File JSON hỏng, root không đúng schema | Fail batch, không publish snapshot |
| Duplicate header keys ảnh hưởng join | Fail enrichment gate; report keys trong restricted diagnostics |
| Row lỗi schema/description | Quarantine với locator/reason, không tự sửa bằng LLM |
| Scope không giải được | Quarantine hoặc giữ blocked record ngoài retrieval, không mix tenants |
| Thiếu unit hoặc extract không chắc | Giữ row với warning/unknown attributes nếu còn hợp lệ |
| Duplicate record IDs | Report/fail validation, không last-write-wins |

Mỗi raw row phải có đúng một disposition: accepted hoặc quarantined; blocked cũng được biểu diễn rõ trong một nhóm, không đếm trùng. Gate publish yêu cầu toàn bộ disposition được account, và số quarantined/warnings phải được người phụ trách chấp nhận theo policy.

## 5. Checklist triển khai theo dependency

Mỗi D-step là một logical change; verify expected/observed trước bước kế tiếp. Checklist chưa tick vì chưa triển khai.

### D0 — Bootstrap package, schemas và config

**Dependency:** không. **Đầu ra:** package CPU-only import được, contracts/config và fabricated fixtures.

- [ ] Tạo `python/pyproject.toml`, lock file và package data-processing tối thiểu; thêm ignore cho venv/cache/generated data, không sửa/di chuyển raw nguồn.
- [ ] Định nghĩa SourceConfig, DomainPolicy, RawRecord, CanonicalEntity, AttributeEvidence, RunManifest và Disposition.
- [ ] Khóa source IDs, namespace, scope-enrichment contract, supported JSON adapter và schema version.
- [ ] Chốt task/identity level; có policy SKU thì vẫn không dùng để tự gán nhãn ở phase này.
- [ ] Thêm fixtures giả cho valid/invalid/null/duplicate/multi-scope input; không copy rows thật vào tests.

**Expected:** validation lỗi có field/reason, không coercion sai; config load lại cùng nghĩa; CLI help không đòi Elasticsearch/GPU/DB.

### D1 — Ingestion, scope enrichment và raw manifest

**Dependency:** D0. **Đầu ra:** immutable ingest snapshot, IDs/provenance và disposition report.

- [ ] Parse JSON array hiện có; hash bytes nguồn trước xử lý; giữ input locator/row index.
- [ ] Kiểm tra header uniqueness rồi join `saBillTaxID → id`; whitelist `companyID` cho scope, không export toàn header vào curated data.
- [ ] Gán record IDs theo contract, validate IDs/scope, xử lý duplicate/collision theo policy.
- [ ] Đưa lỗi vào quarantine, rows hợp lệ có warnings khi cần; reconcile row counts.
- [ ] Không sửa raw file; cùng input/config tái sử dụng content identity thay vì tạo duplicate records.

**Expected với input hash ở mục 2:** account đủ 5.619 rows; 5.619 unique source IDs; 5.619 scope joins qua 1.774 unique headers. Đây là checkpoint raw, không phải expected số accepted của mọi policy tương lai.

### D2 — Profiling và các normalized views

**Dependency:** D1. **Đầu ra:** normalized entities + profile/collision report.

- [ ] Profile missingness, raw/clean/lexical distinct counts, repeated descriptions, IDs/units/scope và numeric patterns.
- [ ] Tạo semantic text qua NFC/whitespace và policy bảo toàn model/dấu thập phân/quy cách.
- [ ] Tạo lexical key riêng, có mapping rõ `đ/Đ` và dấu tiếng Việt; không áp dụng lexical loss vào raw/model evidence.
- [ ] Report collisions và examples chỉ trong restricted diagnostics hoặc fabricated public report.
- [ ] Không deduplicate mất invoice events; repeated descriptions vẫn giữ row IDs/provenance.

**Expected:** normalization idempotent theo policy; raw không thay; `0.5mm`, `TL-027`, `2 x 500g` không bị biến thành thông tin khác. 2.102 raw names không được tuyên bố là 2.102 SKUs.

### D3 — Attribute extraction có source evidence

**Dependency:** D2. **Đầu ra:** attributes có status/evidence + extraction coverage report.

- [ ] Extract theo thứ tự ưu tiên model/code, size/physical quantity, pack specification, unit, color/brand khi có bằng chứng.
- [ ] Giữ evidence field/span hoặc quote, rule/extractor version và observed/derived/missing/ambiguous status.
- [ ] Dùng Decimal cho số đo; phân biệt transaction quantity, pack count và per-unit quantity.
- [ ] Không đoán brand từ kiến thức LLM; `xanh` chưa đủ tự kết luận xanh dương; token alias như `BK` không đổi màu ngoài ngữ cảnh.
- [ ] Report conflicts, ambiguity và coverage theo attribute; giá trị extract được không tự là đúng, cần manual spot-check trên development sample.
- [ ] Dùng fixtures từ rủi ro đã biết của Java extractor/benchmark làm đối chứng, không port nguyên regex rồi coi là đạt.

**Expected:** `2 x 500g` giữ pack count 2 và per-unit mass 500g nếu extract được; `quantity=10` trên invoice không biến thành pack size; `0,5 mm` và `0.5mm` theo cùng numeric policy; mã có số không mặc định kích thước. Không đủ evidence thì unknown, không invented value.

### D4 — Conservative grouping và provisional splits

**Dependency:** D3. **Đầu ra:** split assignments + grouping rationale + leakage-risk report.

- [ ] Giữ source lineage; group repeated/colliding descriptions và các record có identity-key evidence mạnh theo policy chống leakage.
- [ ] Ghi rõ heuristic group không phải gold identity; grouping có thể bao trùm nhiều SKUs để giữ conservative separation.
- [ ] Assign group bằng seed/hash/version; ratio ban đầu 70/15/15 theo groups là cấu hình dự kiến, record ratio có thể khác.
- [ ] Report invoice overlap; nếu protocol yêu cầu invoice-disjoint thì group thêm invoice, đánh giá nguy cơ giant components trước khi áp dụng.
- [ ] Group quá lớn/không chia được phải report để review policy, không cắt group chỉ để đạt tỷ lệ đẹp.
- [ ] Freeze trước augmentation ở phase sau. Nếu gold review phát hiện identity leak thì invalid snapshot/rebuild protocol, không sửa test im lặng.

**Expected:** cùng input/config/seed có cùng assignments; mỗi parent/group thuộc đúng một split; không dùng random split từng row của cùng description. Chưa có gold identity thì không claim đã chứng minh hoàn toàn entity-disjoint.

### D5 — Snapshot export, validation và publish

**Dependency:** D4. **Đầu ra:** snapshot M1 bất biến, manifest và quality/leakage reports.

- [ ] Export canonical entities JSONL + Parquet từ cùng canonical schema; kiểm tra IDs/types/null semantics giữa hai format.
- [ ] Export disposition/quarantine diagnostics, profile, attribute evidence và split assignments; raw diagnostics nhạy cảm có ACL/retention.
- [ ] Manifest khóa input/header hashes, config/schema/extractor/grouping versions, source/scope, counts và artifact checksums.
- [ ] Build vào staging directory trong output root đã validate; publish snapshot directory mới chỉ sau toàn bộ gate pass.
- [ ] Khi fail, không để staging bị hiểu là valid snapshot, không overwrite/delete raw hoặc snapshot đã publish.
- [ ] Run lại cùng content/config có cùng logical content ID; timestamps/logs tách khỏi content hash.

**Expected:** không orphan IDs, không mất disposition, JSONL/Parquet tương đương logic; loader từ chối snapshot chưa publish/hash sai. M1 dùng được mà không cần Elasticsearch, PostgreSQL hoặc GPU.

### D6 — Candidate retrieval lexical trước, semantic sau

**Dependency:** M1 accepted. **Đầu ra:** candidate groups/pairs có retrieval provenance.

- [ ] Tạo research index riêng theo snapshot/config/scope, không ghi lên production catalog/index alias.
- [ ] BM25 baseline trên canonical views; K khởi đầu 20 là budget proposal, không phải tham số đã được chứng minh tối ưu.
- [ ] Bỏ self-pairs, giữ IDs/ranks/scores, deduplicate unordered pairs cho identity task; business mapping có hướng giữ roles.
- [ ] Enforce same scope và split regime trước retrieval. Strict inductive handoff không trộn test parents vào train candidates.
- [ ] Report candidate counts, zero-candidate rate, repeated-name concentration và unique groups; không gọi các chỉ số này là recall khi chưa có gold.
- [ ] Chỉ bổ sung frozen Python embedding sau lexical gate nếu cần tăng coverage; không phụ thuộc TEI và chưa fine-tune encoder ở phase này.

**Expected:** không self/cross-scope/forbidden-cross-split/orphan pairs. Không brute-force 15.783.771 cặp. Với N records, top-K giới hạn khoảng N*K directed candidates trước pair dedup; không coi top-K miss là no-match.

### D7 — Handoff contract cho labeling phase

**Dependency:** D6. **Đầu ra:** labeled-ready nhưng vẫn chưa có nhãn, report M2 và sample review package.

- [ ] Export `candidate_groups.jsonl`, `candidate_pairs.parquet` và `pair_evidence.parquet` có snapshot/index/retrieval versions.
- [ ] Mỗi pair có left/right IDs, scope, source, split, channel ranks/scores và evidence references; `label=null`, `label_source=null`.
- [ ] Chuẩn bị development sample phân tầng để phase labeling định nghĩa guideline/annotation; không tự gán ground truth từ nhóm tên.
- [ ] Kiểm tra no-match status mặc định unknown; không có candidate chỉ là retrieval outcome.
- [ ] Ghi README/CLI usage và immutable handoff manifest; thống nhất receiver contract trước xây UI/LLM labeling.

**Expected:** phase làm nhãn đọc được pairs/evidence mà không parse lại raw hoặc suy tenant; không có bất kỳ label giả nào được đặt bằng default.

## 6. Cấu trúc code và artifact dự kiến

Chỉ tạo modules cần cho phase này, không scaffold toàn hệ thống training/serving:

```text
python/
  pyproject.toml
  dependency lock file
  src/entity_matching/
    schemas/
    ingestion/
    preprocessing/
    datasets/
    retrieval/              chỉ cần khi bắt đầu M2
    cli.py
  configs/
    sources/tax_vthh.json
    domains/material_goods.json
  tests/
    unit/
    integration/
    fixtures/               fabricated, không chứa rows thật
```

Artifact root có thể đặt `data/` local và ignore khỏi Git; không copy raw business data vào docs/tests/public fixtures:

```text
data/
  ingest/<ingest_id>/
    manifest.json
    dispositions.jsonl
    quarantine.jsonl
  snapshots/<snapshot_id>/
    manifest.json
    entities.jsonl
    entities.parquet
    split_assignments.jsonl
    reports/profile.json
    reports/extraction.json
    reports/leakage.json
    reports/disposition.json
  candidates/<candidate_run_id>/
    manifest.json
    candidate_groups.jsonl
    candidate_pairs.parquet
    pair_evidence.parquet
    reports/retrieval.json
```

Raw immutable storage/snapshot pointers và restricted provenance có retention/ACL riêng. Không export address/contact/tax/price/XML chỉ vì chúng có trong raw.

### Canonical entity example

**Ví dụ giả để mô tả contract, không phải row thật; UUID/provenance chỉ là placeholder.**

```json
{
  "schema_version": "entity.v1",
  "entity_id": "example:record-001",
  "source_id": "example:tax_vthh",
  "source_row_id": "example:source-row-001",
  "scope_id": "example:tenant-a",
  "identity_id": null,
  "raw": {"name": "Bút bi TL-027 xanh 0.5mm", "unit_name": "Cây"},
  "normalized": {
    "semantic_text": "Bút bi TL-027 xanh 0.5mm",
    "lexical_key": "but bi tl-027 xanh 0.5mm"
  },
  "attributes": {
    "model": {
      "value": "TL-027",
      "status": "observed",
      "evidence": {"field": "raw.name", "text": "TL-027"},
      "extractor_version": "example:rules-v1"
    },
    "color": {
      "value": "xanh",
      "status": "ambiguous",
      "evidence": {"field": "raw.name", "text": "xanh"},
      "extractor_version": "example:rules-v1"
    }
  },
  "provenance": {"ingest_id": "example:ingest-001", "source_row_position": 0},
  "is_synthetic": false
}
```

Missing attributes giữ status missing/null theo schema, không tự sinh màu/brand. Numeric canonical representation và Decimal serialization phải khóa ở D0/D3, không để JSONL string nhưng Parquet float không tương thích.

## 7. Test matrix và nghiệm thu

| Case | Expected behavior | Gate |
|---|---|---|
| Input hợp lệ hiện có | Reconcile 5.619 rows theo input hash; headers join không nhân dòng | D1 |
| JSON lỗi/root object không hỗ trợ | Batch fail, không publish partial valid snapshot | D1 |
| Duplicate header ID | Không many-to-many expansion; diagnostic/fail policy | D1 |
| Missing/duplicate row ID | Disposition/error rõ, không overwrite hoặc ID theo tên | D1 |
| Scope missing hoặc conflict | Không cross-tenant retrieval, không tự default tenant | D1/D6 |
| Cùng name, khác row IDs | Giữ provenance cả hai; có grouping evidence, không label match | D2/D4 |
| NFC/decomposed Unicode, `đ/Đ`, whitespace | Normalized views theo policy; raw nguyên vẹn; idempotent | D2 |
| `TL-027`, `0.5mm`, `0,5 mm`, `2 x 500g` | Không mất/đổi identity tokens; có evidence/unknown khi không chắc | D2/D3 |
| Invoice quantity khác pack count | Hai concepts không bị nhập nhằng | D3 |
| UnitName missing (51 rows ở raw khảo sát) | Optional warning/missing, không invented unit/pack | D3 |
| `BK`/`xanh` mơ hồ | Không tự đổi sang một màu chắc chắn | D3 |
| Same group/parent ở nhiều rows | Một split; grouping không tạo labels | D4 |
| Giant component | Report/block policy review, không cắt để đẹp ratios | D4 |
| Same content/config rerun | Logical IDs/content hashes ổn định, không duplicate records | D5 |
| Interrupted export/hash mismatch | Không valid publish; snapshot loader từ chối | D5 |
| JSONL/Parquet round-trip | IDs/null/status/evidence và decimal policy tương đương | D5 |
| Self-pair/cross-scope/cross-split pair | Reject hoặc không sinh ngay từ retrieval filtering | D6 |
| Zero candidates | Outcome có report, không label non_match/no_match | D6/D7 |
| Unlabeled export | `label=null`, không negative mặc định | D7 |
| Curated/sample fixtures | Không có thông tin nhạy cảm hoặc raw tenant data thật | M1/M2 |

Unit tests chạy trên fabricated fixtures. Integration read-only với data thật chạy local theo quyền dùng, không coi fixtures công khai là nơi chứa raw. Chưa có labels nên chưa báo F1/mapping accuracy hoặc candidate recall đáng tin.

### Definition of done — M1

- [ ] D0–D5 pass với tests và expected/observed reports.
- [ ] Không sửa raw; mọi row có disposition; IDs/scope/provenance đầy đủ.
- [ ] Semantic/lexical views tách biệt; extract có evidence/unknown, không hallucinate.
- [ ] Có split/lineage plan và leakage limitations rõ; snapshot immutable/reproducible theo content.
- [ ] Schema/CLI/QA reports được document, raw và artifacts nhạy cảm được ignore/protect.

### Definition of done — M2

- [ ] M1 accepted, D6–D7 pass; research index không ảnh hưởng production.
- [ ] Candidate/evidence exports có versions và tuân scope/split; không brute-force/full inferred negatives.
- [ ] Label/no-match semantics đúng: null/unknown đến khi phase làm nhãn xác minh.
- [ ] Labeling phase nhận được contract/README/sample development package, không phải đoán schema lại.

## 8. Thứ tự chạy, ước lượng và rủi ro

```text
D0 → D1 → D2 → D3 → D4 → D5 → nghiệm thu M1
                                      ↓
                              D6 → D7 → nghiệm thu M2
```

Ước lượng sơ bộ cho một người: **M1 khoảng 5–8 ngày làm việc**, M2 lexical khoảng **2–3 ngày** nếu Elasticsearch sẵn. Semantic retrieval, format adapters mới, thay đổi identity policy và manual QA có thể thêm thời gian; đây không phải cam kết deadline.

**Bắt đầu D0 + D1 trước**, không triển khai song song mọi stage phụ thuộc. Sau mỗi logical step, chạy tests nhỏ đúng phần thay đổi rồi mới integration rộng. Không bật LLM augmentation hoặc train model chỉ vì import đã chạy xong.

| Rủi ro | Cách xử lý |
|---|---|
| Học rules từ synthetic benchmark cũ | Chỉ tái dùng làm regression/reference; natural raw/gold độc lập |
| Repeated names bị coi cùng SKU | Group để chống leakage, không làm label; identity review ở phase sau |
| Tenant lấy sai/header join lỗi | Validate uniqueness/scope và reconcile counts trước retrieval |
| Normalization phá model/decimal | Raw/evidence immutable; targeted regression tests |
| Split heuristic còn identity leak | Report limitation; gold audit sau này invalidates snapshot nếu phát hiện leak |
| Overbuild hạ tầng | M1 CLI/file-based; không GPU/DB/API dependency bắt buộc |
| PII lọt vào artifacts/Git/LLM | Whitelist, ignore, restricted provenance, không external calls ở phase này |

## 9. Những quyết định cần xác nhận khi bắt đầu D0

Không chặn việc lập kế hoạch, nhưng phải khóa trước implement/acceptance:

1. Task pilot là identity matching mức SKU hay business mapping; provisional policy không được biến thành gold.
2. Quyền dùng/export dữ liệu và scope key có cần pseudonymization; nơi giữ raw/restricted provenance.
3. Output root, retention và môi trường Python được phép cài; exact dependency lock sau smoke test.
4. Quy tắc quarantine/publish và người duyệt exceptions; unit/date parse lỗi nào blocking.
5. Split regime/ratios, group policy và có bắt buộc invoice-disjoint không.
6. Budget candidate K, có Elasticsearch research riêng và có cần semantic retrieval ngay trong M2 không.

**Kết luận:** phase hoàn tất khi raw thành dataset có thể kiểm tra/tái lập và bàn giao an toàn cho làm nhãn; không phải khi đã có model hoặc các con số similarity cao.

## 10. Nguồn đối chiếu

- Kiến trúc đã chốt: `entity-matching-end-to-end-architecture-plan.md`, đặc biệt L0–L2/L5.
- Hướng nghiên cứu/quality semantics: `weakly-supervised-entity-matching-research-proposal.md`.
- Local raw/header schema/counts, generator synthetic và Java `QueryNormalizer`/`AttributeExtractor` đã đọc để nhận diện rủi ro; chưa port code.
- Pydantic strict validation: `https://docs.pydantic.dev/latest/concepts/strict_mode/`.
- pandas JSON reader và dtype handling: `https://pandas.pydata.org/docs/reference/api/pandas.read_json.html`.
- Arrow/Parquet schema/round-trip: `https://arrow.apache.org/docs/python/parquet.html`.

Trong phiên này chỉ có read-only profiling và viết kế hoạch; chưa tạo canonical dataset, nhãn, Python package hoặc runtime mới.
