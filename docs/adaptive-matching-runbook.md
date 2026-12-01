# Chạy ADAPTIVE với Python mmBERT độc lập

Engine: `D:\Work\MaterialGoodsMatchingEngine`, nhánh `do-an`.
Python server và model: `D:\Work\MaterialGoodsMatchingInference`.

## Các bước chạy local

1. Elasticsearch và TEI E5 từ Engine:

```powershell
cd D:\Work\MaterialGoodsMatchingEngine
docker compose -f infra/elasticsearch/docker-compose.yml up -d --wait elasticsearch
.\infra\tei\scripts\start.ps1 -EmbeddingOnly
```

2. Python server trong terminal riêng:

```powershell
cd D:\Work\MaterialGoodsMatchingInference
uv sync --locked
.\scripts\start.ps1
```

Model mặc định ở `MaterialGoodsMatchingInference/models/mmbert_joint_full`; file lớn không vào Git. Không cần model path trong Java. Để chạy Docker thay cho Python host, dùng `scripts/start.ps1 -Docker` ở project Python. Container mount model read-only; dừng bằng `scripts/stop.ps1`. Không chạy host và container cùng port 8095.

3. Chờ model load/warm-up và kiểm tra:

```powershell
cd D:\Work\MaterialGoodsMatchingInference
.\scripts\test-infrastructure.ps1
```

4. Engine: thêm Program arguments trong IDE:

```text
--spring.profiles.active=dev,adaptive
```

Profile group `dev` hiện tự nạp `adaptive`; `--spring.profiles.active=dev` trong IDE cũng bật E5, attributes và Python joint matcher, tắt GTE. `dev,adaptive` tường minh vẫn hợp lệ. Cần restart Engine sau thay đổi cấu hình và xác nhận log `Matching mode=ADAPTIVE ... jointMatcherEnabled=true ... rerankerEnabled=false`. Giữ HTTP/gRPC ports dev. Cần read alias đã được index đúng và dữ liệu cùng E5 revision; không đòi reindex chỉ vì thêm joint matcher.

**Mặc định gate-policy-file rỗng (`exact-only.v1`):** exact literal duy nhất đã được ES xác minh trên toàn tenant và không hard conflict giữ baseline; các case khác chuyển sang mmBERT nếu đủ 5 ứng viên. Policy entropy synthetic không tự nạp cho catalog công ty vì đã tái hiện lỗi fast path cho ứng viên sai loại hàng/quy cách trên dữ liệu UI thực tế.

Chỉ bật entropy với policy đã kiểm chứng trên catalog đích, bằng biến `MATERIAL_ADAPTIVE_GATE_POLICY_FILE` hoặc đường dẫn tuyệt đối:

```text
--material-matching.search.adaptive.gate-policy-file=D:/policies/target-catalog-entropy.v2.json
```

Đặt `--material-matching.search.adaptive.gate-policy-file=` để dùng `exact-only.v1`. Policy schema 1 cũ không tương thích và bị từ chối ở startup. Policy entropy chỉ fit trên dev có nhãn, khóa trước khi chạy test; policy synthetic không phải calibration trên dữ liệu công ty. Gate entropy vẫn được kiểm chứng riêng bằng benchmark và config mẫu schema 2.

Tài liệu phương pháp, công thức, calibration và cách phối hợp Java/Python đặt tại [Entropy confidence gate trong project Python](../../MaterialGoodsMatchingInference/docs/entropy-confidence-gate.md).

## Hành vi và lỗi

- Mọi description hợp lệ, sau deduplicate, vẫn đi E5 query embedding + BM25/vector retrieval. Không embed lại catalog theo request.
- EASY trả baseline, không gọi mmBERT. Ngoài exact đã xác minh, EASY yêu cầu phân bố Top-5 hợp lệ, không đồng điểm Top-1, semantic khả dụng, không hard conflict và `H <= H_max`. HARD tái sử dụng pool hybrid, gửi đúng 5 candidates vào Python; không gọi GTE hoặc E5 lần hai.
- Query unit là `[missing]` vì gRPC request hiện chưa gửi unit; candidate dùng main unit duy nhất, thiếu hoặc mâu thuẫn thì `[missing]`.
- Joint SELECT: dùng xác suất gốc để xếp candidates; hard attribute conflict, đồng điểm hoặc candidates có cùng name/unit sau normalize sẽ yêu cầu review.
- Joint NONE/REVIEW: wire `UNMATCHED`, confidence 0, không matched rows; không fallback để ép match và không bị habit đổi thành match.
- Python lỗi/timeout/circuit mở: giữ baseline suggestion nếu còn hợp lệ, ghi rõ fallback. Trường hợp top baseline có hard conflict trả REVIEW. Retrieval lỗi mới theo legacy fallback hiện có.
- Dưới 5 candidates: không pad/dummy hoặc gọi joint sai shape; giữ suggestion còn hợp lệ hoặc review.
- Acceptance mặc định giữ six-way argmax của checkpoint. Có thể cấu hình `minimum-select-probability` và `minimum-select-margin` ở `material-matching.search.adaptive`; các ngưỡng này chưa được tune trên traffic thật.

Java client giới hạn 1 request active, chunks tối đa 4 groups, tổng budget 10 giây và queue wait 100 ms theo profile; deadline còn lại của gRPC có thể làm budget ngắn hơn. Python có một worker, batch inference 2 groups và queue 8 jobs. Timeout của caller không làm hai inference chạy chồng nhau. Điều chỉnh upstream gRPC deadline theo kích thước invoice và số đo, không chỉ tăng timeout của model.

## Theo dõi

- Python `GET /health/ready`: model ID/checksum, ready sau verify + warm-up.
- Python response và log có queue/inference milliseconds, không ghi text sản phẩm.
- Engine: `logs/material-match-latency.log` cho baseline và adaptive timing; `logs/material-adaptive-trace.jsonl` có request ID, query index, gate features/version, decision, logits/probabilities và lý do fallback. Gate features có `baselineScores`, `baselineDistribution`, `temperature`, `normalizedEntropy`, `concentrationConfidence=1-H` và `maxNormalizedEntropy`. Đây là độ tập trung, không phải xác suất Top-1 đúng. Không ghi raw description/material IDs vào adaptive trace.
- Metrics: `material_matching.adaptive.query`, `.adaptive.search.latency`, `.joint.batch.latency`, `.joint.service` và `.joint.fallback`.
- A/B hỗ trợ `online-evaluation.control-mode` / `treatment-mode` là LEGACY, HYBRID hoặc ADAPTIVE. Thí nghiệm LEGACY/ADAPTIVE không yêu cầu GTE; HYBRID/ADAPTIVE cần GTE cho control. NONE/REVIEW ghi outcome `ABSTAINED`, tách khỏi lỗi hạ tầng.

## Benchmark và calibration

Các runner tạo index `material-goods-benchmark-adaptive-*`, dùng catalog mock v1 và xóa đúng index thử sau chạy; không dùng business DB hoặc alias phục vụ thật.

```powershell
cd D:\Work\MaterialGoodsMatchingEngine
.\benchmark\scripts\evaluate-adaptive.ps1 -DatasetSplit dev -CompareAllJoint -IncludeNoneFixtures
python benchmark/scripts/calibrate-adaptive-gate.py --report benchmark/reports/adaptive-local/dev.json --output benchmark/reports/adaptive-local/gate-dev.json
.\benchmark\scripts\evaluate-adaptive.ps1 -DatasetSplit test -GatePolicy benchmark/reports/adaptive-local/gate-dev.json -CompareAllJoint -IncludeNoneFixtures
```

Calibration schema 2 chỉ nhận report `dataset_split=dev` có `baselineScores` Top-5, mặc định tối thiểu 30 case và precision quan sát 99%. Script tìm temperature và ngưỡng entropy để tối đa số case giữ baseline; không dùng held-out test để chọn threshold. Không có cấu hình đạt thì thoát lỗi, không ghi policy mới; dùng gate-policy-file rỗng để về exact-only. Output trong `benchmark/reports/adaptive-local` được Git ignore; policy đã freeze có thể được version cùng source.

Đo invoice size bằng `-BatchSize 1|5|20|50`, thêm `-Limit` khi smoke. Các percentile từ ít batch chỉ là số đo tham khảo; cần nhiều mẫu và load concurrency thực tế trước rollout.

### Entropy schema 2 ngày 2026-11-28

Policy benchmark synthetic có `T=0.05`, `H_max=0.74`, fit 120/121 case fast path đúng trên dev (99.17%). Trên test độc lập: bỏ qua mmBERT 118/161 query, 116/118 fast path đúng (98.31%), SELECT đúng 146/153 và NONE đúng 8/8, không fallback. Tổng thời gian 41 batch: ADAPTIVE 22.830 ms so với gọi mmBERT toàn bộ 62.095 ms. Precision test thấp hơn target dev và SELECT còn kém baseline 4 case; kết quả đầy đủ và giới hạn nằm trong tài liệu tại project Python. Policy giữ nguyên sau test, nhưng đã bỏ khỏi default sau khi chẩn đoán catalog thực tế.

### Lịch sử ngày 2026-11-27: gate 5 điều kiện schema 1

Các số dưới đây thuộc gate cũ, không dùng để đánh giá entropy schema 2. Kết quả entropy ngày 28/11/2026 được ghi trong tài liệu tại project Python.

Đã kiểm chứng E5 → ES → gate → Python trên catalog mock 875 vật tư; model đã strict-load và chạy API thật ở cả native lẫn Docker. Lượt regression có 109 test Java, 17 test Python và 4 test calibration pass. Docker mount model read-only; input dài sát budget cũng đã chạy thành công.

Policy `gate-synthetic-dev.v1.json` được fit trên dev (166 SELECT + 8 NONE giả lập), đạt 67/67 case fast path đúng, rồi khóa trước khi chạy test. Trên held-out test gồm 153 SELECT + 8 NONE giả lập:

| Chỉ số | Kết quả |
| --- | --- |
| Không cần gọi mmBERT | 70/161; cả 70 case đều đúng |
| SELECT đúng: baseline / ADAPTIVE | 150/153 / 144/153 |
| NONE giả lập đúng với ADAPTIVE | 8/8 |
| Fallback hạ tầng | 0 |
| Tổng thời gian, batch 4: ADAPTIVE / joint toàn bộ | 16.179 / 25.749 giây; giảm 37,17% |
| p95/batch 4: ADAPTIVE / joint toàn bộ | 686 / 795 ms |

Máy đo i5-10400, khoảng 32 GB RAM, Python FP32 với 6 threads. Lượt thử 50 SELECT theo invoice sizes 1/5/20/50 đều không fallback; batch 50 có một quan sát khoảng 5,6 giây với gate, 7,5 giây với joint toàn bộ. Các số này không đại diện latency production.

Tại checkpoint lịch sử này HYBRID còn là default vì SELECT regression. Cấu hình dev hiện tại đã chuyển sang ADAPTIVE với exact-only; chẩn đoán 8 mô tả từ UI và giới hạn entropy được ghi trong tài liệu tại Python. Bộ synthetic không thay thế nhãn được review trên dữ liệu đích.

## Rollback

```powershell
cd D:\Work\MaterialGoodsMatchingEngine
.\infra\tei\scripts\start.ps1
```

Sau khi GTE healthy, chạy lại Engine với `--spring.profiles.active=dev --material-matching.search.mode=HYBRID --material-matching.search.reranker.enabled=true`. Cần hai override vì dev tự nạp adaptive. GTE giữ nguyên trong infra để rollback; Python server có thể dừng riêng. Không commit, push hoặc chuyển traffic production trong quá trình triển khai local này.
