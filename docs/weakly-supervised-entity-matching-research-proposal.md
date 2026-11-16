# Đề cương nghiên cứu: Entity Matching trong điều kiện thiếu nhãn

Ngày khảo sát: **16/10/2026**. Trạng thái: **đề xuất, chưa có kết quả thực nghiệm**.

Không thay đổi matcher production, không coi benchmark tổng hợp hiện có là Gold Dataset. Nguồn [S1]–[S10] ở cuối tài liệu; audit code là đọc tĩnh, chưa tái lập kết quả.

**Cập nhật yêu cầu:** trọng tâm là từ một list VTHH xây hệ thống làm nhãn có kiểm soát chất lượng, sau đó học bán giám sát cho model mapping và tự phục vụ inference bằng Python thay TEI. Mục 12 chốt thiết kế này; loss silver-only ở mục 5.2 là baseline/warm-start, không phải toàn bộ thuật toán bán giám sát.

## 1. Kết luận và phạm vi

- Một danh sách đủ để khởi động **single-table entity resolution** và sinh synthetic views; không tự tạo ra hai nguồn độc lập hoặc nhãn mapping hóa đơn–catalog thật.
- Có thể xây silver từ cặp tự nhiên có bằng chứng mạnh và augmentation được kiểm soát. Không bảo đảm đủ positive tự nhiên: danh sách có thể không chứa duplicates.
- ZeroER là baseline không cần nhãn cặp; Sudowoodo cung cấp SSL/bootstrap; LEMONADE là ứng viên downstream, không phải turnkey cho một bảng và 0 nhãn. [S1–S3]
- Không nhận “weak supervision + augmentation + lightweight matcher” là đóng góp mới; các phần này đã có nghiên cứu gần. [S4–S7]
- Tập trung giả thuyết: **kiểm tra bằng chứng identity trước khi chấp nhận augmentation, và abstain khi thiếu thông tin, có cải thiện chất lượng nhãn–coverage và matching tự nhiên không?** Novelty chưa được xác nhận.

Tên làm việc: **Constraint-Guided Augmentation with Abstaining Weak Supervision for Low-Label Entity Matching**.

Chỉ dùng “domain-adaptive” khi có cơ chế thích nghi được đánh giá; đổi cấu hình thủ công mới chỉ là domain-configurable.

## 2. Định nghĩa bài toán

Identity matching hỏi hai bản ghi cùng thực thể ở mức định danh đã chốt hay không. Business mapping hỏi mô tả có được phép hạch toán vào mã nội bộ hay không; có thể gồm thay thế, gộp loại và quy đổi theo doanh nghiệp.

Bút khác màu có thể khác SKU nhưng cùng product family. Publication có vấn đề tương tự với preprint/conference/journal versions. Không mặc định màu, năm hoặc venue là hard constraints.

Mỗi task khai báo `task_type`, `identity_level`, `scope_id`, `identity_policy_version` và định nghĩa nhiều target hợp lệ. Không retrieval lẫn tenant nếu nghiệp vụ không cho phép.

**1–N có hai nghĩa:** so một query với N candidates; hoặc một query có nhiều đáp án đúng. Không mặc định mỗi nhóm chỉ có một positive.

Hai tên “Bút bi Thiên Long” thiếu model/màu có thể cùng hoặc khác SKU. Similarity/LLM không bổ sung bằng chứng thực tế bị thiếu. Dùng `match`, `non_match`, `unknown`; thiếu thuộc tính không phải match/mismatch. Không lấy transitive closure của pseudo-match làm ground truth.

| Chế độ | Có thể đánh giá | Không được suy ra |
|---|---|---|
| Single-table tự nhiên | Deduplication trên cặp được kiểm duyệt | Mapping vào catalog chưa có |
| Synthetic two-view cùng parent | Robustness với biến đổi đã định nghĩa | Hai nguồn độc lập, lỗi tự nhiên |
| Hóa đơn và catalog thật | Matching/mapping theo policy và scope | Gold từ lựa chọn UI chưa xác minh |

Chưa có catalog thật thì ứng dụng ở hai chế độ đầu; benchmark công khai có hai nguồn dùng kiểm tra cross-source matching.

## 3. Khảo sát và audit phương pháp

### 3.1 ZeroER — SIGMOD 2020

ZeroER giải ER không cần nhãn cặp bằng mô hình phân phối similarity match/non-match, xử lý phụ thuộc feature và khai thác transitivity; không đơn thuần đặt ngưỡng cosine. [S1]

- Phù hợp baseline khi có schema/features có ý nghĩa và đủ cặp ứng viên.
- Chỉ có tên thì cần similarity features từ nhiều góc nhìn, không giả vờ chúng độc lập.
- Blocking vẫn cần đo coverage; không có nhãn không có nghĩa không có giả định/siêu tham số.
- Transitivity dành cho identity equivalence, không chuyển nguyên xi sang business mapping có hướng.
- Single-table cần duplicates thật; không tự sinh positives nếu thực tế bảng không có duplicates.

### 3.2 Sudowoodo — ICDE 2023

Sudowoodo học biểu diễn contrastive/self-supervised cho nhiều tác vụ data integration, gồm blocking/matching và các setting ít/không nhãn. Đây là ứng viên representation learning từ dữ liệu thô. [S2]

**Cảnh báo zero-label:** có cờ `--zero` không có nghĩa toàn pipeline độc lập với gold. Tại commit `75fa5260586b2904fe45c4a8eacff50e980f5346`, `selfsl/bootstrap.py` đếm positive từ `dataset.labels[:hp.size]` để xác định lượng pseudo-positive/negative. Phải audit phụ thuộc này trước khi gọi biến thể là strict zero-label. Nếu lấy prior tỷ lệ match từ gold thì công bố supervision bổ sung. [S2-code]

Tách `Sudowoodo-reproduction` theo giả định tác giả và `Sudowoodo-no-gold-prior` là biến thể nghiên cứu; biến thể sau dùng policy cố định/unlabeled estimate, có sensitivity analysis, không đọc gold để tính prior.

### 3.3 LEMONADE

LEMONADE kết hợp LLM-guided augmentation, counterfactual records và transfer từ biểu diễn lớn sang matcher nhỏ. Nhà xuất bản ghi **Knowledge-Based Systems, volume 335, ngày 28/02/2026**, article 115238. DOI `10.1016/j.knosys.2025.115238` và repo `lemonade_kbs25` có hậu tố 2025 nhưng không phải năm của số tạp chí. [S3]

Tại commit **`2e83b871cee55e771490b8dd3c1b57da317030ff`**, code đọc `trainset`, `validset`, `testset`; `serialize_entity_pairs` đọc labels. Recipe không trực tiếp giải đầu vào một bảng và 0 nhãn cặp. Cần Silver Dataset trước hoặc sửa recipe. [S3-code]

| Bằng chứng tại commit trên | Nhận định và việc cần kiểm chứng |
|---|---|
| `main.py:433`, `main.py:441`, `main.py:451`, `main.py:469`: quét ngưỡng trên labels test, báo best test F1 | Oracle threshold, không phải held-out deployment evaluation. Chọn ngưỡng validation trong low-label; strict zero-label khóa policy trước |
| `main.py:376` reset `best_f1` mỗi epoch; `main.py:393` lưu `model.state_dict()` trực tiếp | Không giữ global best xuyên epoch; in-memory tensor có thể còn tham chiếu state đang cập nhật. Cần deep-copy/save checkpoint và kiểm tra model/matcher cùng epoch |
| `util.py:537`: `embB_ct = self.embeddingsB[row_ct['id_B']]`, dù có `self.embeddingsB_ct` dòng 483 | Nhánh counterfactual lấy embedding bảng gốc. Test sentinel embeddings và row alignment trước khi thay |
| `main.py:242`, `main.py:325`: `KLDivLoss` nhận trực tiếp matcher outputs | Kiểm tra log-prob/prob, normalization, chiều KL, temperature, detach và teacher semantics |
| `main.py:211`: minimize `lambda * (1 - cosine(encoded, encoded_ct))` | Với lambda dương và cộng loss, nhánh này kéo gần, không đẩy xa. Đối chiếu ý nghĩa counterfactual trong paper, không đổi dấu mù quáng |

Đây là nhận định về snapshot code, không chứng minh số trong paper được tính bằng snapshot này. Chưa chạy mô hình, chưa biết mức ảnh hưởng của từng điểm, chưa sửa upstream.

### 3.4 Nghiên cứu lân cận và novelty

| Công trình | Phần đã có | Hệ quả |
|---|---|---|
| Snorkel [S4] | Kết hợp weak LFs/abstention và modeling nhãn nhiễu | LF + label model không tự thành đóng góp mới |
| Ground Truth Inference for Weakly Supervised EM [S5] | Ràng buộc quan hệ trong suy luận weak labels | “Thêm consistency constraints” cần đối chứng trực tiếp |
| Rotom [S6] | Augmentation cho data integration, gồm EM | “Domain-aware augmentation” cần khác biệt cụ thể |
| LLM labeling→student, preprint tháng 6/2026 [S7] | Gán nhãn LLM, matcher nhỏ và review hướng theo xung đột thuộc tính | “LLM-label→student” hoặc “LLM xem conflict” là đối chứng gần, không nhận là mới |
| Ditto [S8] | Supervised pretrained-LM pair matcher | Baseline low-label/reference, không phải zero-label nguyên bản |

Đây là khảo sát có mục tiêu, chưa phải systematic review đầy đủ. Trước chốt novelty cần đọc full paper/phụ lục và so acceptance policy, nguồn nhãn, noise model, split protocol của các đối chứng gần nhất.

## 4. Bootstrap Silver Dataset từ một danh sách

### 4.1 Cặp tự nhiên

1. Giữ raw text, source row ID, tenant, thời gian/ngôn ngữ; chỉ xuất dữ liệu được phép, đã xử lý thông tin nhạy cảm.
2. Profile duplicates, missingness, normalization collisions, numeric tokens, đơn vị và khả năng extract attributes.
3. Retrieve trong chính bảng bằng lexical/fuzzy + embedding; bỏ self-pair, deduplicate cặp vô hướng và giữ nguồn/rank riêng.
4. Positive LF cần đủ bằng chứng identity theo policy: định danh chuẩn đã kiểm tra chất lượng cộng thuộc tính tương thích. Tên giống hệt nhưng thiếu identity keys vẫn có thể abstain.
5. Negative LF chỉ dùng xung đột identity đáng tin ở cả hai phía; không suy model code từ tokenization mơ hồ.
6. Aggregate và giữ unknown khi thiếu/bất đồng bằng chứng; không gán negative cho candidates chưa chọn.

Không tìm được positives đủ chắc thì ghi **bootstrap tự nhiên chưa khả thi**, không nới ngưỡng để đạt số lượng. Chuyển SSL + synthetic pretraining, đánh giá benchmark có gold độc lập.

### 4.2 Synthetic views có provenance

Chung parent không đủ bảo đảm label match nếu biến đổi làm mất phần phân biệt identity.

| Biến đổi | Điều kiện chấp nhận | Reject/abstain khi |
|---|---|---|
| Đổi thứ tự cụm | Không đổi quan hệ thuộc tính/model/quy cách | Đổi cấu trúc mã hoặc `2 x 500g` |
| Dấu/spacing | Không nhập nhằng identity keys; giữ raw | Tạo collision hoặc mất numeric token |
| Viết tắt | Từ điển theo ngữ cảnh, không chạm mã | Có nhiều nghĩa hoặc trùng prefix model |
| Đơn vị | Cùng đại lượng/quy cách/mức identity | Gộp pack/unit không được phép |
| Rút gọn | Còn đủ bằng chứng nhận diện | Xóa thuộc tính duy nhất phân biệt candidates |
| Thay key tạo negative | Anchor positive đáng tin; key thực sự quyết định identity | Anchor unknown; key không quyết định; tổ hợp synthetic bất hợp lệ |

Counterfactual negative bắt đầu từ **positive anchor đã chấp nhận**. Từ unknown/negative, thay target có thể vô tình biến thành match. Không mặc định mọi counterfactual đều non-match.

Synthetic negatives không chứng minh mặt hàng tương ứng tồn tại trong catalog, không thay hard negatives tự nhiên. Thuộc tính LLM bịa/thêm phải đánh dấu synthetic, không trình bày như dữ kiện quan sát.

Giữ riêng `natural_weak` và `synthetic_validated`; report chất lượng, số samples, unique parents và trọng số từng loại. Clustering chỉ là evidence tool: cùng cluster không tự là positive, khác cluster không tự là negative.

## 5. Phương pháp: kiểm soát tính hợp lệ trước khi học

### 5.1 Giả thuyết và cơ chế

Sai nhãn augmentation có thể do record gốc thiếu thông tin xác nhận identity, không chỉ do LLM sinh sai. Acceptance policy kiểm tra **observability + identity constraints + candidate ambiguity** có thể giảm nhiễu so với similarity hoặc LLM-only. Tên tạm: `Constraint-Guided Abstaining Augmentation`, chưa nhận là thuật toán mới đã công bố.

Với cặp gốc `(a,b)` và biến đổi `T`:

1. Extract attributes kèm span nguồn, version, trạng thái `observed`, `derived`, `missing`, `ambiguous`.
2. Generator rule/LLM đề xuất `(a,T(b))`; lưu thay đổi được yêu cầu và thay đổi thực tế.
3. Validator tách khỏi generator kiểm tra schema, identity keys, unit/quantity, thay đổi ngoài ý muốn và thuộc tính phân biệt trong candidate neighborhood.
4. Trả `preserve`, `change`, `abstain` kèm reason codes. Hỏi cùng LLM “đúng không?” không tạo hai bằng chứng độc lập.
5. Chỉ inherit label khi preserve và anchor đủ tin; chỉ gán negative cho change khi anchor positive đủ tin và policy xác nhận đổi identity.
6. Thiếu key/extractor không chắc/candidate ambiguity chưa giải được ⇒ abstain, không điền thuộc tính thiếu để gán nhãn.

Validator chỉ kiểm tra điều kiện mã hóa, không chứng minh sự thật thế giới. Tách kênh generator/validator không bảo đảm độc lập thống kê. Domain config chứa identity policy/allowed transforms; core dùng chung. Report công cấu hình thủ công, không nhầm với model transfer.

### 5.2 Aggregation và loss tối thiểu

LF trả `{-1,0,+1}` = abstain/non-match/match. Bắt đầu voting có abstention và family weights cố định, sau mới thử label model. LF chung encoder/rule family không độc lập; kiểm tra identifiability, prior và collapse của label model. [S4]

Student dùng sigmoid theo từng cặp, hỗ trợ nhiều positives:

```text
L = sum_i w_i * BCE(p_theta(a_i, b_i), y_tilde_i) / sum_i w_i
```

Chỉ accepted labeled samples đi vào tổng. `w_i` là reliability weight, không gọi calibrated probability khi chưa kiểm chứng. Không có accepted samples thì dừng supervised step, không gán unknown thành negative hoặc chia 0.

Consistency trên preserve views là thí nghiệm phụ. Không thêm đồng thời KD/contrastive/ranking/nhiều loss trước khi chứng minh acceptance policy hữu ích. Ranking phải mask unknown và hỗ trợ multi-positive, không mặc định one-hot softmax.

### 5.3 Ranh giới đóng góp

- **Kế thừa:** retrieval, embeddings, LF aggregation, SSL, LLM augmentation, student và pairwise-to-candidate scoring.
- **Ứng viên đóng góp:** acceptance phụ thuộc observability, loại biến đổi và cạnh tranh candidates; phân tích lỗi augmentation dưới missingness/domain shift.
- **Đóng góp thực nghiệm:** protocol chống leakage, natural gold độc lập, cost/coverage frontier nhiều domain, matched-budget ablations.
- **Không tự là mới:** pipeline tổng thể, JSON schema, wrapper 1–N, “conflict thì review”.

Nếu full-paper review thấy cơ chế tương đương đã có, định vị replication/audit + cải tiến thực nghiệm/ứng dụng hoặc thu hẹp cơ chế; không tạo tên mới cho tổ hợp cũ.

## 6. Dataset tổng quát và truy vết

### 6.1 Files

| File | Trường chính | Bất biến |
|---|---|---|
| `dataset_manifest.json` | version, task, scope, identity policy, sources, split regime, hashes, access/license | Không đưa dữ liệu doanh nghiệp vào repo công khai |
| `entities.jsonl` | record ID, source, scope, raw, attributes, provenance, synthetic flag | Record ID không tự là canonical identity |
| `candidate_groups.jsonl` | query ID, candidates/ranks, retrieval version, catalog snapshot, search scope | Candidate rỗng không phải no-match |
| `pair_evidence.jsonl` | pair IDs, features, conflicts, LF outputs/versions | Không đọc gold để tính evidence |
| `silver_labels.jsonl` | weak labels/weights, method, lineage, verification status | Unknown label null; không ghi đè gold |
| `gold_labels.jsonl` | judgments, reviewer/adjudication, evidence scope, completeness | Tách quyền truy cập khỏi zero-label training |
| `augmentation.jsonl` | parent IDs, operator, before/after, validator reasons, descendants | Cùng lineage ⇒ cùng split |
| `domain_configs.json` | identity keys, extraction, allowed operators, abstention | Version + manual effort được lưu |
| `split_assignments.jsonl` | record/root/group IDs, split, grouping basis | Heuristic group không gọi gold identity cluster |

### 6.2 Ví dụ schema, không phải dữ liệu/kết quả thật

Trong triển khai mỗi object là một dòng JSONL. Ví dụ entity:

```json
{
  "entity_id": "example:q1",
  "source_id": "invoice_source",
  "scope_id": "example:tenant_a",
  "identity_level": "sellable_sku",
  "raw": {"name": "Bút bi TL-027 xanh 0.5mm"},
  "attributes": {
    "model": {"value": "TL-027", "status": "observed", "evidence": "TL-027"},
    "color": {"value": "blue", "status": "derived", "evidence": "xanh"}
  },
  "provenance": {"source_row_id": "example:row1", "extractor_version": "example:v1"},
  "is_synthetic": false
}
```

Candidate group không chứa gold để tránh leak vào serving:

```json
{
  "group_id": "example:g1",
  "query_id": "example:q1",
  "scope_id": "example:tenant_a",
  "catalog_snapshot_id": "example:catalog_v1",
  "candidates": [
    {"entity_id": "example:c1", "ranks": {"bm25": 1, "embedding": 2}},
    {"entity_id": "example:c2", "ranks": {"bm25": 2, "embedding": 1}}
  ],
  "search_scope": "retrieved_subset",
  "retrieval_version": "example:hybrid_v1"
}
```

Silver chưa đủ bằng chứng:

```json
{
  "pair_id": "example:p1",
  "left_id": "example:q1",
  "right_id": "example:c1",
  "label": null,
  "status": "abstain",
  "label_source": "natural_weak",
  "weak_probability": null,
  "reliability_weight": null,
  "reason_codes": ["IDENTITY_KEY_MISSING_ON_TARGET"],
  "evidence_ids": ["example:e1"],
  "dataset_version": "example:v1"
}
```

Query judgment chưa đủ phạm vi:

```json
{
  "judgment_id": "example:j1",
  "query_id": "example:q1",
  "known_positive_ids": [],
  "known_negative_ids": [],
  "assessment_scope": "retrieved_subset",
  "exhaustive_positive_set": false,
  "catalog_match_status": "unknown",
  "annotation_status": "unreviewed",
  "reviewer_ids": [],
  "identity_policy_version": "example:sku_v1"
}
```

Empty positives không phải gold no-match. Recall@K theo toàn relevant set cần `exhaustive_positive_set=true`; còn lại chỉ report recall trên known positives và giới hạn của nó. Các IDs trong ví dụ là placeholders, cần thực thể/evidence tương ứng khi xây dataset thật.

### 6.3 Split và chống leakage

1. Chia natural parents/identity groups trước fit/augmentation; descendants/counterfactuals/views cùng split.
2. Report official split của benchmark để so sánh, và entity-disjoint split riêng nếu xây được identity groups. Không gọi pair split là entity-disjoint khi chưa kiểm tra.
3. Group mọi record cùng identity qua cả hai nguồn, không chỉ left ID. Single-table identity chưa biết thì dùng conservative collision/lineage groups và audit rủi ro còn lại.
4. Không dùng test gold chọn rules, threshold, prompt, checkpoint, class prior hay negative ratio.
5. Strict inductive không dùng test entities để train encoder/fit normalization, IDF, projection, label model hoặc generator. Inference có thể index catalog test đã khóa, không fit lại model từ đó.
6. Nếu dùng unlabeled test entities trong training, gọi transductive và report riêng. Shared catalog là setting khác entity-disjoint.
7. Mask labels trên benchmark pair list đã curated không tương đương bắt đầu từ full tables và retrieval; công bố selection bias.

## 7. Thiết kế thực nghiệm

### 7.1 Câu hỏi nghiên cứu

- **RQ1:** Policy có tăng silver precision ở cùng coverage không; có tránh false confidence dưới missingness tốt hơn similarity/LLM-only không?
- **RQ2:** Khớp data volume, class ratio, backbone và budget thì silver đã kiểm tra có cải thiện natural-gold matching không?
- **RQ3:** Lợi ích còn giữ ở domain mới không có target labels hoặc có budget nhỏ không? Chi phí cấu hình domain mới là bao nhiêu?

Latency/compression là mục tiêu phụ, chưa cần thành hướng novelty độc lập.

### 7.2 Datasets và ngân sách

MVP: Amazon–Google (products), DBLP–ACM (publications) và natural VTHH pilot nếu có gold. WDC Products [S9] mở rộng theo tài nguyên; ghi đúng version/scenario/split. Hai datasets products không thay bằng chứng cross-domain với publication. VTHH synthetic hiện có chỉ dùng regression/robustness, không làm test chính.

| Setting | Train/selection | Gold và giới hạn |
|---|---|---|
| Strict zero-gold toàn cục | Không gold train/validation ở bất kỳ domain; khóa policy/parameters trước | Test do evaluator chấm, không feedback để sửa trên cùng test |
| Zero-target-label transfer | Có thể có labeled source, không target train/validation labels | Công bố source supervision; không gọi zero-gold toàn cục |
| Low-label | Target train M = 50/100/200/500 pair judgments; validation budget V riêng | Tổng chi phí M + V, cộng công rules/configuration |
| Supervised reference | Gold train/validation theo protocol | Mốc tham chiếu, không phải upper bound tuyệt đối |

Xem gold audit rồi sửa LF/threshold là supervision vào phát triển dù không đưa gold vào loss. Chỉ che nhãn lúc `.fit()` chưa đủ để strict zero-label. Gold public dùng chọn recipe rồi chuyển domain phải gọi đúng zero-target-label transfer.

### 7.3 Baselines phân tầng

| Nhóm | Baseline | Mục đích |
|---|---|---|
| Retrieval | BM25, fuzzy/token, pretrained embedding, hybrid | Đo candidate coverage độc lập matcher |
| No-label ER | ZeroER; Sudowoodo reproduction/no-gold-prior khi khả thi | So phương pháp học unlabeled |
| Silver đơn giản | Fixed similarity thresholds + abstain; LF majority; label model | Tách aggregation khỏi augmentation |
| Augmentation | Generic same-parent, rule-only, LLM-only, proposal + validator | Kiểm tra cơ chế chính |
| LLM supervision | LLM-label→cùng student; conflict-review khi tái lập được [S7] | Đối chứng gần; khớp token/cặp budget |
| Downstream | Cùng lightweight student cho từng silver; LEMONADE sau audit | Không lẫn backbone với label quality |
| Low-label | Ditto/student gold-only và silver+gold [S8] | Learning curve theo budget |

Tách (A) fixed identical candidate pool để so pair decisions và (B) end-to-end từ full tables với retrieval. Không so pair F1 trên curated pool với F1 full retrieval như cùng metric.

### 7.4 Ablations bắt buộc

1. Full versus bỏ observability/identity validator.
2. Bỏ candidate-neighborhood ambiguity check, giữ phần khác.
3. Không abstain versus abstain; đo quality–coverage frontier, không chỉ một threshold có lợi.
4. Generic versus identity-aware augmentation, cùng parents, số samples, class ratio và student.
5. Natural silver-only, synthetic-only, kết hợp và không augmentation.
6. Có/không hard negatives/conflict LFs; đo false-negative rate riêng.
7. Fixed versus learned aggregation, cùng features/data budget.

Missingness experiments mask attributes trên input copies nhưng giữ gold identity; không nhầm masking với thay danh tính. Chọn thiết kế bằng development data, không bằng test.

### 7.5 Metrics và mẫu số

- **Pair P/R/F1:** báo prevalence/pool; unknown gold không coi negative; natural tách synthetic.
- **Hit và Recall@K:** hit = có ít nhất một relevant; Recall = tỷ lệ relevant được retrieve. Khác nhau khi multi-positive; khai báo query-average/aggregation.
- **MRR@K:** relevant đầu tiên; query có match nhưng retrieval miss nhận 0. Gold no-match không ở ranking denominator, chấm detection riêng.
- **Silver precision:** audit accepted positives/negatives riêng, ngẫu nhiên/stratified độc lập; oversample strata thì dùng sampling weights.
- **Coverage:** accepted labeled pairs / examined pairs; thêm query coverage, unique parents/identities để synthetic duplicates không inflate số liệu.
- **Selective prediction:** risk–coverage curve, review rate, accepted-pair precision. Chỉ calibration khi setting cho phép validation labels.
- **No-match:** P/R/F1 hoặc PR curve trên catalog-wide judgments đủ bằng chứng; retrieval miss không là ground-truth absence. Natural no-match tách controlled catalog-removal setting.
- **Latency:** p50/p95 tổng và từng stage; warm/cold, batch, K, hardware, network/cache. Offline LLM labeling cost tách online inference.
- **Budget:** gold pair/query reviews, người/giờ, manual rules, LLM calls/tokens, teacher/encoder resources; report cả test annotation cost dù không dùng train.

MVP ít nhất 3 seeds, tăng 5 khi đủ tài nguyên. Bootstrap CI theo query/identity group, không coi cặp chung parent độc lập. Không dùng test CI để quay lại tune chính test.

### 7.6 Decision policy và no-match

Hai tầng output:

- Model/policy: `accepted_matches`, `review_required`, `no_accepted_candidate`.
- Annotation/catalog evidence: `catalog_match_status = present | absent | unknown`.

`no_accepted_candidate` không đồng nghĩa absent. Chạy scorer toàn catalog vẫn có false negatives nên không tự chứng minh ground-truth no-match. Chỉ xác nhận absence theo identity policy/catalog snapshot khi phạm vi đã được kiểm chứng đủ.

Multi-positive xét từng candidate theo threshold/policy khóa trước, không buộc duy nhất top-1. RRF/cosine/reranker score không tự là xác suất match.

## 8. Gold độc lập

1. Guideline match/non-match/unknown và identity level trước annotation; SKU tách business mapping.
2. Chọn natural queries/cặp qua nhiều kênh, có random và hard/ambiguous strata, không chỉ candidates của proposal.
3. Pilot khoảng 300 natural queries nếu đủ nguồn lực: dự toán, không mặc định đủ statistical power. Đếm cả pair judgments và thời gian review.
4. Hai annotators độc lập một phần/toàn bộ theo budget, adjudicate bất đồng, giữ unknown; không nhìn pseudo-label/score khi có thể.
5. Test và silver audit do evaluator giữ; error analysis phục vụ chỉnh phương pháp dùng development partition, còn test chưa xem.
6. Top-K annotation chỉ xác nhận relevance trong phạm vi đó. Không đủ xác minh all positives/catalog absence thì không report full Recall@K/natural no-match như đã có gold đầy đủ.
7. Precision cao trên vài chục mẫu không chứng minh silver “99% chính xác”; cần CI và sampling design phù hợp.

## 9. Liên hệ codebase

Tái sử dụng normalization/extraction, legacy exact/token/fuzzy, hybrid lexical/vector/fusion, attribute checks, reranker và offline evaluation infrastructure. Không cần sửa request path để làm nghiên cứu.

- `benchmark/datasets/v1/README.md`: catalog giả, closed-set synthetic benchmark, không thay natural gold/cross-domain evidence.
- `benchmark/scripts/generate-material-goods-benchmark.js`: biến đổi mô tả và tạo fake targets; ID ổn định/split theo concept không tạo hai nguồn độc lập.
- `MaterialMatchingGrpcServiceImpl`: `SUGGESTED`, `UNMATCHED` và ranking scores không phải catalog-wide ground truth.
- `src/main/proto/material_matching.proto`: map theo raw description; research dataset cần record/query IDs để không gộp nhầm dòng trùng mô tả. Chưa cần sửa contract runtime.
- Đường feedback có trong code không chứng minh đã có lịch sử mapping đáng tin làm gold.

Nên triển khai module offline riêng, chỉ nối serving sau khi có bằng chứng chất lượng.

## 10. Lộ trình và tiêu chí dừng

Thời gian là ước lượng phụ thuộc GPU/LLM/annotation budget.

| Giai đoạn | Đầu ra | Gate |
|---|---|---|
| 1 — 1 tuần | Guideline, dữ liệu được phép, manifest, frozen splits, profiling | Task/labels/scope rõ; synthetic không trộn gold |
| 2 — 1–2 tuần | Retrieval baselines, ZeroER/SSL smoke reproduction, LEMONADE audit tests nếu dùng | Không leakage; metrics đúng; không đổi nhiều model cùng lúc |
| 3 — 1–2 tuần | LF evidence, lineage, validator MVP | Silver audit độc lập; precision–coverage đã đo |
| 4 — 2 tuần | Cùng student, matched-budget ablations, transfer | Lợi ích natural gold, tách data-size/backbone effects |
| 5 — 1 tuần | Frozen test, seeds/CI, cost/latency, failure analysis | Kết luận phù hợp bằng chứng, giữ kết quả âm |

Không có positives đáng tin thì không giả tạo nhãn; ưu tiên SSL/public benchmarks. Validator chỉ giảm coverage nhưng không cải thiện frontier thì giả thuyết chưa được hỗ trợ. Lợi ích mất khi khớp samples/backbone thì không nhận là đóng góp phương pháp. Không có catalog/gold thật thì chỉ kết luận ứng dụng pilot. Novelty trùng thì replication/audit hoặc thu hẹp cơ chế.

**Bước tiếp theo giá trị nhất:** profile nguồn VTHH được phép, chốt identity policy và cố định một public dataset/split. Chưa fine-tune LEMONADE hoặc chạy LLM hàng loạt.

## 11. Nguồn và giới hạn kiểm chứng

Đã khảo sát nguồn gốc/abstract/repo/code liên quan; chưa tái lập thí nghiệm, chưa hoàn tất full-paper novelty review. URLs dạng code phục vụ truy vết.

- **[S1] ZeroER.** Wu et al., *ZeroER: Entity Resolution using Zero Labeled Examples*, SIGMOD 2020. `https://arxiv.org/abs/1908.06049` ; `https://github.com/chu-data-lab/zeroer`.
- **[S2] Sudowoodo.** Wang et al., *Sudowoodo: Contrastive Self-supervised Learning for Multi-purpose Data Integration and Preparation*, preprint 2022; ICDE 2023. `https://arxiv.org/abs/2207.04122` ; `https://github.com/megagonlabs/sudowoodo`. Repository dùng title variant *Contrastive Self-supervised Learning for End-to-End Data Integration* trong BibTeX; khi trích dẫn bản hội nghị cần lấy metadata bản đó.
- **[S2-code]** Commit `75fa5260586b2904fe45c4a8eacff50e980f5346`, `train_bt.py`, `selfsl/bootstrap.py`. `https://github.com/megagonlabs/sudowoodo/tree/75fa5260586b2904fe45c4a8eacff50e980f5346`.
- **[S3] LEMONADE.** Dou et al., *Weakly-supervised entity matching via LLM-guided data augmentation and knowledge transfer*, Knowledge-Based Systems 335, 115238, 28/02/2026. DOI `10.1016/j.knosys.2025.115238`. `https://www.sciencedirect.com/science/article/pii/S0950705125022725` ; `https://github.com/lemonade3576/lemonade_kbs25`. Đọc abstract/section snippets và code, chưa truy cập toàn văn paper.
- **[S3-code]** Commit `2e83b871cee55e771490b8dd3c1b57da317030ff`, `main.py`, `util.py`. `https://github.com/lemonade3576/lemonade_kbs25/tree/2e83b871cee55e771490b8dd3c1b57da317030ff`.
- **[S4] Snorkel.** Ratner et al., *Snorkel: Rapid Training Data Creation with Weak Supervision*, PVLDB 2017. `https://arxiv.org/abs/1711.10160`.
- **[S5]** Wu et al., *Ground Truth Inference for Weakly Supervised Entity Matching*, preprint 13/11/2022, trang tác giả ghi SIGMOD 2023. `https://arxiv.org/abs/2211.06975`.
- **[S6] Rotom.** Miao et al., *Rotom: A Meta-Learned Data Augmentation Framework for Entity Matching, Data Cleaning, Text Classification, and Beyond*, SIGMOD 2021. `https://github.com/megagonlabs/rotom` ; bản paper tác giả: `https://www.miaozhengjie.com/assets/pdf/rotom-sigmod21.pdf`. Cần đối chiếu full recipe trước chốt baseline; chưa tái lập.
- **[S7]** Steiner và Bizer, *Labeling Training Data for Entity Matching Using Large Language Models*, preprint **27/06/2026**. `https://arxiv.org/abs/2606.28823`. Đã đọc các phần workflow, label post-processing và setup; chưa tái lập.
- **[S8] Ditto.** Li et al., *Deep Entity Matching with Pre-Trained Language Models*, PVLDB 2020. `https://arxiv.org/abs/2004.00584`.
- **[S9] WDC Products.** `https://webdatacommons.org/largescaleproductcorpus/wdc-products/`.
- **[S10] Local evidence.** `benchmark/datasets/v1/README.md`, generator, proto, hybrid service và gRPC implementation; working tree 16/10/2026 có thay đổi trước phiên làm việc, không thuộc đề cương này.

## 12. Thiết kế chốt: labeling system → semi-supervised training → Python serving

### 12.1 Phạm vi và giới hạn

Đầu vào ban đầu là một list VTHH chưa gán nhãn. Xây ba khối độc lập: hệ thống làm nhãn có QA, training offline, inference service Python. Không chỉ thay HTTP endpoint của model pretrained rồi coi là đã có model mapping được học.

MVP đề xuất có human-in-the-loop để tạo một lượng nhỏ nhãn tin cậy. Nếu toàn bộ labels chỉ do rule/LLM sinh, gọi đúng weakly supervised/self-training; không coi silver là gold để tuyên bố supervised seed sạch. Gold train, gold validation và gold test là ba tập có mục đích riêng.

Chỉ từ một list thì giai đoạn đầu học pairwise identity/deduplication và robustness trên các view có kiểm soát. Không tự suy ra mapping nghiệp vụ vào một catalog chưa có; giai đoạn ứng dụng phải bổ sung catalog và judgments theo identity/mapping policy đã chốt.

### 12.2 Luồng dữ liệu

```text
List VTHH
  → profile + normalization + attribute extraction
  → candidate pairs tự nhiên, không self-pairs
  → weak labeling / augmentation có validator
  → review queue + random audit + adjudication
  → versioned snapshot:
       G_train: human-verified train labels
       S_train: accepted weak/synthetic labels + provenance/weights
       U_train: chưa có nhãn đủ tin, không tự gán negative
       G_valid: chọn model/threshold trong setting cho phép
       G_test: evaluator giữ độc lập
  → supervised warm-start
  → semi-supervised training với G_train + S_train + U_train
  → offline evaluation + promotion gate
  → immutable model artifact
  → Python inference service
```

Split theo parent/identity group trước augmentation. Reviewer chỉ sửa train/dev partitions trong vòng phát triển. Test có thể được annotate độc lập nhưng không đưa vào review queue để tune phương pháp.

### 12.3 Cơ chế kiểm soát chất lượng nhãn

- Trạng thái review tách khỏi nhãn: proposed, accepted_weak, needs_review, verified, rejected; verified vẫn có thể mang label unknown khi thiếu bằng chứng.
- Mỗi nhãn giữ nguồn evidence, LF/generator/model version, reviewer/adjudication, thời điểm và lý do thay đổi. Đổi nhãn tạo revision, không ghi đè mất lịch sử.
- Hard conflicts, thiếu identity key, generator/validator bất đồng và multi-candidate ambiguity chuyển review; score cao không được vượt veto về xung đột đáng tin.
- Review queue kết hợp uncertainty/disagreement và random sample. Chỉ review mẫu khó gây selection bias, không dùng accuracy trên queue đó như precision tổng của silver.
- Audit accepted positives và negatives riêng theo strata/domain/operator; report coverage, CI và lỗi đặc trưng. Người làm QA không nhìn dự đoán khi có thể.
- Training chỉ đọc snapshot đã duyệt; label/model thay đổi không tự lọt vào training run đang diễn ra.
- Release gate dựa trên precision–coverage trên development QA, natural validation performance và regression tests; target số cụ thể phải chốt theo mức lỗi chấp nhận được, không đặt tùy tiện trong đề cương.

### 12.4 Bán giám sát, không chỉ train trên silver

Đề xuất thử teacher–student có consistency, lấy Mean Teacher làm nguồn phương pháp chứ không mặc định kết quả thị giác sẽ chuyển sang Entity Matching. Teacher EMA là phương án thử nghiệm, không phải thành phần đã triển khai. [S11]

```text
L_total = L_gold(G_train)
        + alpha * L_weak(S_train, reliability_weights)
        + beta  * L_unlabeled(U_train, teacher, admissible_views, acceptance_mask)
```

Warm-start bằng gold và silver đã kiểm soát. Với unlabeled pairs, teacher đề xuất soft targets; chỉ áp dụng pseudo-label/consistency khi thỏa acceptance policy, không ép mọi unknown thành nhị phân. Consistency chỉ dùng biến đổi bảo toàn task label; nếu view làm mất identity thì mask loss đó. Confidence là tín hiệu, không là bằng chứng đúng; threshold chọn trên validation được phép và teacher targets không backpropagate vào teacher.

Không lấy toàn bộ candidates chưa chọn làm negatives. Giữ multi-positive semantics. Teacher/student cùng sai có thể reinforcement lỗi nên QA/random audit tiếp tục, nhưng nhãn thêm được tính vào annotation budget và run mới có snapshot/version mới.

Baseline bắt buộc: gold-only; gold+silver không unlabeled loss; gold+unlabeled; full gold+silver+unlabeled. Khớp backbone, train budget và candidate pool để xác nhận phần bán giám sát thực sự có ích.

### 12.5 Python service thay TEI

MVP đề xuất: Python package chung cho training/inference, PyTorch/Sentence Transformers cho model, FastAPI cho HTTP. Training là job/process riêng, không chạy trong request hoặc chiếm chung GPU serving không kiểm soát. Load artifacts khi startup; readiness chỉ pass sau khi model/tokenizer/manifest được kiểm tra và warm-up. [S12–S13]

Hai vai trò model phải phân biệt:

- Embedding model cho retrieval/indexing. MVP nên giữ frozen encoder, phục vụ encoder đó bằng Python thay TEI.
- Pair matcher/cross-encoder được fine-tune bằng pipeline bán giám sát, score query–candidate và hỗ trợ reranking/multi-positive decisions. Cross-encoder không tự thay embedding API vì không xuất embedding từng record. [S12]

Giữ Java/gRPC, tenant routing và Elasticsearch ở giai đoạn đầu; thêm Python adapters sau khi contract được chốt. Code hiện có `EmbeddingProvider` và `RerankerClient` làm điểm nối, nhưng implementation/wiring TEI hiện tại vẫn cần thay; chỉ đổi base URL không đủ cho thiết kế mới.

Contract đề xuất, chưa triển khai:

| Endpoint | Trách nhiệm |
|---|---|
| `GET /health/live` | Process đang sống |
| `GET /health/ready` | Artifact đã load/warm-up và tương thích |
| `GET /model-info` | Model/tokenizer/dataset versions, embedding dimension, score semantics |
| `POST /embed` | Batch embedding, quy ước query/document rõ ràng, ổn định thứ tự |
| `POST /score-pairs` | Batch query–candidate scores với record/pair IDs, matcher version |

Tenant scope được kiểm tra trước retrieval; service không âm thầm trộn tenants. Timeout, batch limits, backpressure và fallback phải explicit. Không gọi output sigmoid là calibrated confidence nếu chưa kiểm tra calibration.

Nếu fine-tune embedding model về sau, catalog vectors phải regenerate trên index/version tương thích; cùng dimension vẫn chưa đảm bảo cùng vector space. Không trộn query encoder mới với catalog vectors cũ. Chỉ thay pair matcher khi frozen encoder không đổi thì không cần re-embed vì thay matcher.

### 12.6 Thứ tự triển khai

1. Labeling MVP: import list, candidate generation, review/adjudication, QA report, immutable export.
2. Gold/silver warm-start baseline và dataset/split verification.
3. Thêm unlabeled loss + teacher–student, chạy ablations và QA vòng lặp.
4. Python inference API, parity/contract tests, Java adapters, rồi mới bỏ TEI khỏi target runtime.

Không chọn backbone cụ thể hoặc scaffold training tự động khi chưa biết field/sample list, ngôn ngữ, GPU budget và identity policy. Có thể làm labeling MVP trước để tránh vừa xây model vừa đoán định nghĩa nhãn.

Nguồn bổ sung:

- **[S11]** Tarvainen và Valpola, *Mean teachers are better role models: Weight-averaged consistency targets improve semi-supervised deep learning results*, NeurIPS 2017. `https://arxiv.org/abs/1703.01780`.
- **[S12]** Sentence Transformers official documentation: cross-encoder training/usage và retrieve–rerank. `https://www.sbert.net/docs/cross_encoder/training_overview.html` ; `https://www.sbert.net/examples/sentence_transformer/applications/retrieve_rerank/README.html`.
- **[S13]** FastAPI official documentation, *Lifespan Events*, model loading ở startup. `https://fastapi.tiangolo.com/advanced/events/`.
