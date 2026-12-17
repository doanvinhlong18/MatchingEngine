# Elasticsearch Hybrid MVP local

> Đối chiếu code ngày 14/10/2026. Xem [hiện trạng/evidence](../../docs/README.md) và [runbook đầy đủ](../../docs/semantic-search-local-runbook.md).

Local stack pin Elasticsearch/Kibana `8.19.20`, bind `127.0.0.1:9200/5601`, **security bật** (basic auth, không TLS): tài khoản, mật khẩu và cách vận hành xem [SECURITY_SETUP.md](SECURITY_SETUP.md). Model embedding là `intfloat/multilingual-e5-small` revision `919cfbe11fbf4f1b9bb321007c46c14feaf84227`, vector 384 chiều. Dev mặc định dùng TEI `8093`; ONNX float32 là provider cấu hình thay thế. Artifact ONNX nằm trong `models/` và không commit Git.

## Khởi động và kiểm tra

```powershell
.\infra\elasticsearch\scripts\start.ps1
.\infra\elasticsearch\scripts\test-infrastructure.ps1
.\infra\elasticsearch\scripts\bootstrap-index.ps1
```

Chỉ cần `download-model.ps1` khi chọn provider `local-onnx`; TEI dùng model cache riêng trong Docker volume, khởi động bằng `infra/tei/scripts/start.ps1`.

Kibana: `http://localhost:5601`. Elasticsearch: `http://localhost:9200`. Chạy `bootstrap-index.ps1` nhiều lần phải idempotent. Script chỉ tạo write alias; read alias được coordinator switch sau L1. Request readiness chỉ kiểm tra read alias tồn tại, không tự đọc watermark hay xác minh coverage/freshness/model.

Stop không xóa volume:

```powershell
.\infra\elasticsearch\scripts\stop.ps1
```

## Full reindex

Điều kiện trước khi execute: Kafka/CDC/normalizer đang chạy, `material-search-indexer-v1` truy cập được hai source DB, TEI healthy (hoặc ONNX đã tải nếu chọn local provider) và chọn một physical generation mới. Giữ process phục vụ ở `LEGACY`, indexer của process đó tắt; process reindex sẽ bật indexer riêng. Nếu `000002` đã tồn tại/đang phục vụ, chọn generation mới thay vì chạy lại ví dụ nguyên xi.

```powershell
$env:MATERIAL_SEARCH_EMBEDDING_PROVIDER='tei'
$env:MATERIAL_SEARCH_EVALUATION_ENABLED='false'
.\infra\elasticsearch\scripts\run-full-reindex.ps1 -PhysicalIndex material-goods-v1-000002
.\infra\elasticsearch\scripts\run-full-reindex.ps1 -PhysicalIndex material-goods-v1-000002 -Execute
```

Dry-run là mặc định và không gọi full scan/switch alias; không thay thế preflight SQL/coverage/barrier. Khi execute, coordinator chuyển write alias sang generation mới, ghi L0, keyset scan 500 dòng, ghi snapshot external version `1`, chờ live dirty offsets (external version `offset+2`) đạt vector L1 rồi atomic-switch read alias. Evidence được ghi tại `target/full-reindex-watermark.json`.

## Chạy application

```powershell
$env:MATERIAL_SEARCH_ENABLED='true'
$env:MATERIAL_SEARCH_EMBEDDING_ENABLED='true'
$env:MATERIAL_SEARCH_INDEXER_ENABLED='true'
$env:MATERIAL_SEARCH_MODE='SHADOW'
mvn spring-boot:run -Dspring-boot.run.profiles=local
```

Profile `dev` hiện mặc định `HYBRID`, physical index `000002`, TEI và indexer bật. Đoạn trên chủ động override `SHADOW` để so sánh sau reindex. Bootstrap môi trường mới phải override `LEGACY`/indexer tắt như runbook, không dựa vào default dev. Full Phase 3 đã pass local held-out gate; baseline TEI/ONNX fail lịch sử không đồng nghĩa full pipeline fail. Chỉ phục vụ hybrid ở môi trường đích sau gate dữ liệu/quality/hardening phù hợp.

Artifact local ngoài Git ghi generation `000002` READY ngày 05/09/2026 với `54.777` active documents; không xem đây là xác nhận live alias hoặc production rollout.

Indexer commit offset sau Elasticsearch ACK hoặc retry/DLQ ACK. Transient retry `1s/5s/15s → 1m → 10m → 1h`, tier 1h lặp vô hạn. Poison data vào DLQ retention vô hạn; unknown exception lưu diagnostic, pause partition và không commit.

Replay DLQ dry-run mặc định:

```powershell
.\infra\elasticsearch\scripts\replay-index-dlq.ps1 -SourceId eb99-gr1
.\infra\elasticsearch\scripts\replay-index-dlq.ps1 -SourceId eb99-gr1 -Partition 0 -Offset 100 -Execute
```

## Query mẫu

Các query kiểm tra health, alias, document, tenant, BM25, tombstone,
embedding và Kafka source position nằm tại:

    infra/elasticsearch/material-goods-queries.http

Mở http://localhost:5601/app/dev_tools#/console, copy query cần dùng và
nhấn Ctrl+Enter. Các query xem document đã loại field embedding để không
trả về vector 384 chiều.

## Evaluation

```powershell
.\benchmark\scripts\evaluate-elasticsearch-hybrid.ps1
.\benchmark\scripts\evaluate-elasticsearch-hybrid.ps1 -EnforceGate
```

Output:

- `benchmark/reports/v1/accuracy-elasticsearch-hybrid.json`
- `benchmark/reports/v1/accuracy-elasticsearch-hybrid-summary.json`

Chỉ tune RRF/candidate size trên `queries-dev.json`; `queries-test.json` là held-out quality gate.

Để đánh giá pipeline dev hiện tại bằng TEI + attributes + reranker, dùng
`benchmark/scripts/evaluate-phase3.ps1 -EnforceGate`; xem `benchmark/datasets/v1/README.md`.
