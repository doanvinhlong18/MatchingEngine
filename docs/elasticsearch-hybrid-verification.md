# Elasticsearch Hybrid MVP local — verification

Ngày verify gần nhất: 2026-08-24.

## Đã pass

- `docker compose config`: pin Elasticsearch/Kibana `8.19.20`, local bind và persistent volume hợp lệ.
- Elasticsearch `8.19.20` và Kibana healthy tại `9200/5601`.
- Bootstrap physical index/write alias chạy lặp idempotent; read alias không tạo trước L1.
- Model ONNX và tokenizer đúng pinned revision/checksum:
  - model: `ca456c06b3a9505ddfd9131408916dd79290368331e7d76bb621f1cba6bc8665`;
  - tokenizer: `0b44a9d7b51c3c62626640cda0e2c2f70fdacdc25bbbd68038369d14ebdf4c39`.
- Compile production + test source thành công.
- Unit test mới: pooling theo attention mask, L2 norm, 384 chiều, dirty identity/source validation, tombstone và external version `offset+2`.
- Integration benchmark dùng production ONNX + Elasticsearch BM25/kNN/RRF đã ghi đủ hai report.
- Integration test đã bắt và sửa hai lỗi adapter: `HEAD 404` false-positive readiness và pretty-printed bulk NDJSON.

## Kết quả held-out test

| Metric | Kết quả | Gate | Trạng thái |
|---|---:|---:|---|
| Accuracy@1 | 94,12% | ≥ 94,77% | Fail |
| Recall@5 | 98,69% | ≥ 98,69% | Pass |
| Exact regression | 0 | 0 | Pass |
| Batch 153 query | 3.599 ms | ≤ 10.000 ms cho 172 | Pass |
| Single-query warmed p95 | 1.092 ms | ≤ 500 ms | Fail |

Kết luận: technical pipeline chạy end-to-end, nhưng `qualityGatePassed=false`. Giữ response mode `legacy`; có thể bật `shadow` để đo. Không bật `hybrid` cho người dùng.

## Phase 2.9 — TEI embedding local

Đã verify ngày 2026-08-22:

- TEI CPU `1.9.3` pin digest Linux AMD64 `sha256:c26a226262ad4ff3330fb30b76653c1bb65da2fcf413b92284545a010e0a8a48`.
- Model `intfloat/multilingual-e5-small` pin revision `919cfbe11fbf4f1b9bb321007c46c14feaf84227`.
- Compose hợp lệ; model cache persistent; container healthy tại `127.0.0.1:8093`; Matching Engine HTTP `8084` và gRPC `9095` không đổi.
- Live smoke `/health`, `/info`, `/embed` trả hai vector chuẩn hóa 384 chiều.
- 6 unit tests ONNX/TEI pass; TEI provider đã test prefix, batching, normalize, dimension và HTTP 429 transient.
- Parity query/passage tiếng Việt giữa TEI và pinned ONNX đạt cosine `>=0,995`.
- Report riêng: `accuracy-elasticsearch-hybrid-tei.json` và `accuracy-elasticsearch-hybrid-tei-summary.json`.

| Metric TEI | Kết quả | Gate | Trạng thái |
|---|---:|---:|---|
| Accuracy@1 | 94,12% | ≥ 94,77% | Fail |
| Recall@5 | 98,69% | ≥ 98,69% | Pass |
| Exact regression | 0 | 0 | Pass |
| Batch 153 query | 5.885 ms | ≤ 10.000 ms cho 172 | Pass |
| Single-query warmed p95 | 1.152 ms | ≤ 500 ms | Fail |

Quyết định rollout: `qualityGatePassed=false`; giữ `legacy`, chưa tạo generation/full reindex catalog thật, chưa switch read alias và chưa gỡ ONNX fallback.

## Phase 3 — local + staged-ready verification

Đã verify tĩnh/unit/integration/live benchmark ngày 2026-08-24:

- Attribute schema v1 bao phủ model, màu, count, measurement và product family theo benchmark dev; thiếu thuộc tính không tạo conflict.
- Validator chạy trước reranker; exact code/name được bảo vệ; all-rejected fallback về ranking trước validation.
- TEI reranker client phục hồi score theo index, fail-open theo từng query và có circuit breaker `20/10/50%/30s/3`.
- Integration test giữ Top-5 contract, kiểm tra hard reject, soft penalty reorder, exact bypass và reranker failure giữ ranking.
- Benchmark report có MRR@5/NDCG@5, bốn mode ablation và grid tuning dev. Grid chính không đạt latency nên mở rộng margin chặt; cấu hình khóa là shortlist `5`, margin `0,01`.
- Dev: Accuracy@1 `97,59%`, Recall@5 `98,80%`, MRR@5 `98,19%`, NDCG@5 `98,35%`, exact regression `0`, p95 `69 ms`, batch `4.823 ms`.
- Held-out full Phase 3: Accuracy@1 `96,08%`, Recall@5 `98,69%`, MRR@5 `97,22%`, NDCG@5 `97,60%`, exact regression `0`, p95 `71 ms`, batch `5.186 ms`; cao hơn TEI baseline về MRR/NDCG và `qualityGatePassed=true`.
- Targeted test: `30` test, `0` failure/error, `1` conditional skip.
- Full Maven suite: `70` test, `0` failure/error, `3` opt-in/conditional skip. `contextLoads` dùng cổng gRPC ngẫu nhiên để không xung đột service local.
- Live smoke pass cho Elasticsearch `9200`, TEI embedding `8093` và TEI reranker `8094`.

Kết luận: Phase 3 **Complete local + staged-ready**. Attribute/reranker vẫn là feature flag độc lập, mặc định tắt; wire contract tiếp tục trả `SUGGESTED` với Top-1 + Top-5, không có confidence auto-map.

## Chưa verify/không được đánh dấu hoàn thành

- Full reindex thật trên GR1/GR2 và L1 alias switch chưa chạy trong phiên này vì cần source DB credentials/runtime CDC đầy đủ.
- Staged insert/update/delete đồng thời với full scan chưa chạy.
- Dev/UAT security, TLS/credential hardening, dashboard và alert chưa triển khai.
- Golden vector SentenceTransformers độc lập chưa được commit; runtime checksum, dimension và L2 đã verify.
- Remote ML Service, GPU và Learning-to-Rank nằm ngoài MVP; Phase 3 không phụ thuộc các hạng mục này.
