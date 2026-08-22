# Elasticsearch Hybrid MVP local

Local stack pin Elasticsearch/Kibana `8.19.20`, bind `127.0.0.1:9200/5601`, security tắt chỉ cho local. Model embedding là `intfloat/multilingual-e5-small` revision `919cfbe11fbf4f1b9bb321007c46c14feaf84227`, ONNX float32 384 chiều. Artifact model nằm trong `models/` và không commit Git.

## Khởi động và kiểm tra

```powershell
.\infra\elasticsearch\scripts\start.ps1
.\infra\elasticsearch\scripts\test-infrastructure.ps1
.\infra\elasticsearch\scripts\download-model.ps1
.\infra\elasticsearch\scripts\bootstrap-index.ps1
```

Kibana: `http://localhost:5601`. Elasticsearch: `http://localhost:9200`. Chạy `bootstrap-index.ps1` nhiều lần phải idempotent. Script chỉ tạo write alias; read alias chỉ được switch sau L1.

Stop không xóa volume:

```powershell
.\infra\elasticsearch\scripts\stop.ps1
```

## Full reindex

Điều kiện trước khi execute: Kafka/CDC/normalizer đang chạy, `material-search-indexer-v1` truy cập được hai source DB, model đã tải và chọn một physical generation mới.

```powershell
.\infra\elasticsearch\scripts\run-full-reindex.ps1 -PhysicalIndex material-goods-v1-000002
.\infra\elasticsearch\scripts\run-full-reindex.ps1 -PhysicalIndex material-goods-v1-000002 -Execute
```

Dry-run là mặc định. Khi execute, coordinator chuyển write alias sang generation mới, ghi L0, keyset scan 500 dòng, ghi snapshot external version `1`, chờ live dirty offsets (external version `offset+2`) đạt vector L1 rồi atomic-switch read alias. Evidence được ghi tại `target/full-reindex-watermark.json`.

## Chạy application

```powershell
$env:MATERIAL_SEARCH_ENABLED='true'
$env:MATERIAL_SEARCH_EMBEDDING_ENABLED='true'
$env:MATERIAL_SEARCH_INDEXER_ENABLED='true'
$env:MATERIAL_SEARCH_MODE='SHADOW'
mvn spring-boot:run -Dspring-boot.run.profiles=dev
```

Giữ `LEGACY` trước full reindex. Sau khi index READY chỉ chuyển `SHADOW`. Không đặt `HYBRID` khi report quality gate còn false.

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
