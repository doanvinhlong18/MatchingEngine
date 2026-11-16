# Elasticsearch Hybrid MVP local — verification

Đối chiếu code/artifact gần nhất: **2026-10-14**. Các phép đo live/benchmark tháng 8 bên dưới là checkpoint lịch sử, không phải kiểm thử chạy lại hôm nay. Xem [hiện trạng và evidence](README.md).

## Đối chiếu hiện trạng — 2026-10-14

- Source dev mặc định `HYBRID`, TEI embedding và attributes/reranker/indexer/normalizer bật. Property class mặc định search tắt/`LEGACY`; production profile chưa bật semantic tường minh.
- Hybrid lỗi fallback toàn request; hybrid trả rỗng ở một query chỉ fallback query đó. Embedding lỗi có thể chạy lexical-only; reranker lỗi giữ ranking trước rerank.
- `isReadAliasReady()` kiểm tra alias tồn tại, không đọc watermark/kiểm tra coverage, freshness hay model revision.
- Artifact ngoài Git `target/full-reindex-watermark.json` ghi generation `000002` READY, hoàn tất ngày 05/09/2026 16:14:12 UTC+7; GR1 `21.814`, GR2 `32.963`, tổng `54.777` active documents. Report được ghi sau L1/count check và alias activation trong coordinator.
- `L0=L1` trên cả sáu partition trong artifact này: có evidence full scan local, chưa chứng minh case concurrent changes. Không dùng watermark lịch sử để xác nhận live alias hoặc staged/production.
- Surefire XML ngày 13/10/2026: `90` tests, `0` failure/error, `3` skipped. Hai XML tháng 8 là lần chạy khác; không cộng thành một suite mới `92` tests.
- Online A/B đã có contract, assignment, exposure/feedback và decision report; default disabled. Không có kết quả online thực tế được dùng để kết luận rollout trong tài liệu này.

Không chạy lại Maven/benchmark, không reset connector/reindex và không gọi live hạ tầng trong lần cập nhật tài liệu này.

## Checkpoint ONNX — đã pass tháng 8/2026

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

## Checkpoint ONNX — kết quả held-out test

| Metric | Kết quả | Gate | Trạng thái |
|---|---:|---:|---|
| Accuracy@1 | 94,12% | ≥ 94,77% | Fail |
| Recall@5 | 98,69% | ≥ 98,69% | Pass |
| Exact regression | 0 | 0 | Pass |
| Batch 153 query | 3.599 ms | ≤ 10.000 ms cho 172 | Pass |
| Single-query warmed p95 | 1.092 ms | ≤ 500 ms | Fail |

Kết luận tại checkpoint ONNX: technical pipeline chạy end-to-end nhưng `qualityGatePassed=false`; khi đó giữ `legacy`/`shadow`. Không dùng kết luận baseline lịch sử này để ghi đè gate full Phase 3 hoặc default dev hiện tại.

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

Quyết định tại checkpoint 22/08/2026: `qualityGatePassed=false`; khi đó chưa full reindex/switch alias. ONNX được giữ là provider cấu hình thay thế, không phải fallback tự động khi TEI lỗi. Xem mục hiện trạng để biết evidence reindex local mới hơn.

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

Kết luận benchmark: Phase 3 **Complete local + staged-ready**. Attribute/reranker có feature flag độc lập; hiện dev mặc định bật, property class mặc định tắt. Wire contract vẫn `SUGGESTED` với một Top-1 + tối đa bốn alternatives, không có confidence auto-map. Report đã lưu là closed-set synthetic benchmark với `875` vật tư và `153` query test, không phải số liệu production.

## Chưa verify/không được đánh dấu hoàn thành

- Có watermark full reindex local GR1/GR2 ngày 05/09/2026, nhưng chưa xác nhận live alias/count/model/freshness hoặc rollout staged/UAT/production trong lần cập nhật tài liệu này.
- Staged insert/update/delete đồng thời với full scan chưa chạy.
- Dev/UAT security, TLS/credential hardening, dashboard và alert chưa triển khai.
- Golden vector SentenceTransformers độc lập chưa được commit; runtime checksum, dimension và L2 đã verify.
- Remote ML Service, GPU và Learning-to-Rank nằm ngoài MVP; Phase 3 không phụ thuộc các hạng mục này.
