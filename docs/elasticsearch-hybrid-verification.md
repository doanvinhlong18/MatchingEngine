# Elasticsearch Hybrid MVP local — verification

Ngày verify: 2026-08-21.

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

## Chưa verify/không được đánh dấu hoàn thành

- Full reindex thật trên GR1/GR2 và L1 alias switch chưa chạy trong phiên này vì cần source DB credentials/runtime CDC đầy đủ.
- Staged insert/update/delete đồng thời với full scan chưa chạy.
- Dev/UAT security, TLS/credential hardening, dashboard và alert chưa triển khai.
- Golden vector SentenceTransformers độc lập chưa được commit; runtime checksum, dimension và L2 đã verify.
- Remote ML Service, GPU, cross-encoder và Learning-to-Rank nằm ngoài MVP.
