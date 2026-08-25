# Chạy semantic search local từ đầu đến cuối

BE nghiệp vụ ở `9000` chạy độc lập. Tài liệu này thiết lập Matching Engine `8084`/gRPC `9095` và semantic index lần đầu.

## Flow tổng

```text
Dữ liệu đã có trong SQL Server
    -> full reindex đọc trực tiếp DB
    -> TEI embedding 8093
    -> Elasticsearch generation 000002

Thay đổi mới trong SQL Server
    -> SQL Server CDC
    -> Debezium/Kafka Connect
    -> raw CDC topic
    -> normalizer trong Matching Engine
    -> dirty topic
    -> indexer
    -> Elasticsearch

Query từ BE 9000
    -> gRPC 9095
    -> BM25 + vector search
    -> attribute validation
    -> TEI reranker 8094
    -> Top-1/Top-5 liên quan nhất
```

Full reindex xử lý dữ liệu đang có sẵn trong DB. CDC chỉ đồng bộ create/update/delete phát sinh từ lúc connector chạy.

## A. Thiết lập lần đầu

### 1. Khởi động hạ tầng Docker

Mở Docker Desktop rồi chạy:

```powershell
cd D:\Work\MaterialGoodsMatchingEngine

.\infra\elasticsearch\scripts\start.ps1
.\infra\kafka\scripts\start.ps1
.\infra\tei\scripts\start.ps1
```

Kết quả:

- Elasticsearch `9200` và Kibana `5601`.
- Kafka `9092` và Kafka Connect `8083`.
- TEI embedding `8093` và reranker `8094`.

Vì sao cần: Spring Boot không tự khởi động các dependency Docker này.

### 2. Bootstrap Elasticsearch và Kafka

Chạy một lần:

```powershell
.\infra\elasticsearch\scripts\bootstrap-index.ps1
.\infra\kafka\scripts\bootstrap-topics.ps1
.\infra\kafka\scripts\test-infrastructure.ps1
```

Vì sao cần: Elasticsearch cần mapping/write alias ban đầu; Kafka đang tắt auto-create topic. Các script này idempotent.

### 3. Kiểm tra CDC và đăng ký connector

Khai báo credential thật, không giữ nguyên dấu `<...>`:

```powershell
# GR1
$env:MATERIAL_CDC_GR1_DB_HOST='10.100.122.150'
$env:MATERIAL_CDC_GR1_DB_PORT='1433'
$env:MATERIAL_CDC_GR1_SQLCMD_HOST='10.100.122.150'
$env:MATERIAL_CDC_GR1_SQLCMD_PORT='1433'
$env:MATERIAL_CDC_GR1_DB_USER='<sql-user>'
$env:MATERIAL_CDC_GR1_DB_PASSWORD='<sql-password>'

# GR2
$env:MATERIAL_CDC_GR2_DB_HOST='10.100.122.166'
$env:MATERIAL_CDC_GR2_DB_PORT='1433'
$env:MATERIAL_CDC_GR2_SQLCMD_HOST='10.100.122.166'
$env:MATERIAL_CDC_GR2_SQLCMD_PORT='1433'
$env:MATERIAL_CDC_GR2_DB_USER='<sql-user>'
$env:MATERIAL_CDC_GR2_DB_PASSWORD='<sql-password>'
```

Nếu source DB chưa được bật CDC, khai báo admin credential rồi chạy một lần:

```powershell
$env:MATERIAL_CDC_GR1_ADMIN_USER='<cdc-admin>'
$env:MATERIAL_CDC_GR1_ADMIN_PASSWORD='<password>'
$env:MATERIAL_CDC_GR2_ADMIN_USER='<cdc-admin>'
$env:MATERIAL_CDC_GR2_ADMIN_PASSWORD='<password>'

.\infra\kafka\scripts\configure-source-cdc.ps1
```

Kiểm tra và đăng ký connector:

```powershell
.\infra\kafka\scripts\test-source-cdc.ps1
.\infra\kafka\scripts\register-sqlserver-connector.ps1
.\infra\kafka\scripts\test-connector-status.ps1
```

Yêu cầu: cả hai connector và task đều `RUNNING`.

Vì sao cần: connector đọc transaction log mới và đẩy thay đổi vào raw Kafka topic. Sau khi đăng ký, connector tự chạy lại cùng Kafka Connect; không cần đăng ký mỗi ngày.

### 4. Chỉ khi gặp stale offset: reset connector offset

Chỉ chạy nếu lỗi chứa `change stream ... is no longer available`:

```powershell
$connectUrl = 'http://localhost:8083'
$connectors = @(
    'material-goods-eb99-gr1-local',
    'material-goods-eb99-gr2-local'
)

foreach ($connector in $connectors) {
    Invoke-RestMethod -Method Put -Uri "$connectUrl/connectors/$connector/stop"
}

Start-Sleep -Seconds 2

foreach ($connector in $connectors) {
    Invoke-RestMethod -Method Delete -Uri "$connectUrl/connectors/$connector/offsets"
    Invoke-RestMethod -Method Put -Uri "$connectUrl/connectors/$connector/resume"
}

Start-Sleep -Seconds 5
.\infra\kafka\scripts\test-connector-status.ps1
```

Vì sao cần: SQL Server đã dọn transaction log tại offset cũ. Dữ liệu hiện hữu không mất vì full reindex sẽ đọc trực tiếp trạng thái hiện tại của DB.

### 5. Chạy Matching Engine lần đầu bằng IDE

Run Configuration:

- Active profile: `dev`.
- Working directory: `D:\Work\MaterialGoodsMatchingEngine`.
- Xóa các environment variable cũ có thể ghi đè config, đặc biệt `MATERIAL_SEARCH_INDEXER_ENABLED=true`.

Profile `dev` tại thời điểm trước reindex phải có:

```text
search.enabled=true
search.mode=LEGACY
embedding.provider=tei
cdc.normalizer.enabled=true
search.indexer.enabled=false
```

Bấm Run/Debug một lần và giữ process chạy. Trong console phải có:

```text
Started CDC normalizer ...
```

Vì sao cần:

- Normalizer giữ toàn bộ thay đổi xảy ra trong lúc scan DB vào dirty topic.
- `LEGACY` tránh phục vụ semantic khi read alias chưa sẵn sàng.
- Indexer IDE tắt để full-reindex process kiểm soát generation và alias.

### 6. Chạy full reindex bằng PowerShell

Giữ IDE đang chạy. Mở PowerShell khác:

```powershell
cd D:\Work\MaterialGoodsMatchingEngine

$env:MATERIAL_SEARCH_EMBEDDING_PROVIDER='tei'
$env:MATERIAL_SEARCH_EMBEDDING_ENDPOINT='http://localhost:8093'
```

Chạy dry-run:

```powershell
.\infra\elasticsearch\scripts\run-full-reindex.ps1 `
    -PhysicalIndex material-goods-v1-000002
```

Nếu dry-run thành công, chạy thật:

```powershell
.\infra\elasticsearch\scripts\run-full-reindex.ps1 `
    -PhysicalIndex material-goods-v1-000002 `
    -Execute
```

Process tạm sẽ:

1. Tạo/switch write alias sang generation `000002`.
2. Chụp Kafka offset `L0`.
3. Scan dữ liệu hiện hữu từ GR1 và GR2.
4. Tạo embedding bằng TEI `8093`.
5. Bulk index vào Elasticsearch.
6. Chụp `L1` và chờ indexer bắt kịp thay đổi phát sinh trong lúc scan.
7. Switch read alias và ghi watermark `READY`.

Xem tiến độ ngay trong terminal chạy script qua log:

```text
Full reindex source=... cursor=... activeIndexed=...
Full reindex READY index=material-goods-v1-000002 ...
```

Vì sao cần: Debezium dùng `snapshot.mode=no_data`, nên dữ liệu đã tồn tại trước khi connector chạy phải được backfill bằng full DB scan.

### 7. Xác nhận reindex hoàn tất

```powershell
Get-Content .\target\full-reindex-watermark.json
Invoke-RestMethod 'http://localhost:9200/_cat/aliases/material-goods-read-v1?format=json'
Invoke-RestMethod 'http://localhost:9200/material-goods-read-v1/_count'
```

Chỉ chuyển sang `HYBRID` khi:

- Watermark có `"status": "READY"`.
- Read alias trỏ tới `material-goods-v1-000002`.
- Document count lớn hơn `0`.

### 8. Chuyển Matching Engine sang HYBRID

Dừng process IDE. Cấu hình runtime cuối cùng:

```text
MATERIAL_SEARCH_MODE=HYBRID
MATERIAL_SEARCH_PHYSICAL_INDEX=material-goods-v1-000002
MATERIAL_SEARCH_INDEXER_ENABLED=true
MATERIAL_CDC_NORMALIZER_ENABLED=true
```

Có thể đặt các giá trị này trong IDE Run Configuration hoặc đổi default tương ứng trong `application-dev.yml`. Sau đó Run/Debug lại.

Sau khi JVM lên:

- Normalizer chuyển raw CDC thành dirty event.
- Indexer cập nhật Elasticsearch liên tục.
- Query chạy BM25 + vector embedding + attribute validation + reranker.
- BE `9000` nhận kết quả qua gRPC `9095`.

### 9. Kiểm tra runtime và gọi API

```powershell
$config = Invoke-RestMethod 'http://localhost:8084/management/configprops'
$search = $config.contexts.materialmatchingservice.beans.PSObject.Properties |
    Where-Object Name -like 'material-matching.search-*' |
    Select-Object -ExpandProperty Value |
    Select-Object -ExpandProperty properties

$search | Select-Object enabled,mode,physicalIndex,readAlias,embedding,attributes,reranker,indexer
Test-NetConnection localhost -Port 9095
```

Yêu cầu: `enabled=true`, `mode=HYBRID`, provider `tei`, attributes/reranker/indexer bật và gRPC `9095` mở. Sau đó gọi lại API qua BE `9000`.

## B. Những lần chạy sau

Nếu Docker volume và index `000002` vẫn còn, chỉ cần:

```powershell
cd D:\Work\MaterialGoodsMatchingEngine

.\infra\elasticsearch\scripts\start.ps1
.\infra\kafka\scripts\start.ps1
.\infra\tei\scripts\start.ps1
.\infra\kafka\scripts\test-connector-status.ps1
```

Sau đó bấm Run/Debug IDE một lần với cấu hình `HYBRID` cuối cùng.

Không cần chạy lại bootstrap, đăng ký connector, reset offset hoặc full reindex. Chỉ full reindex lại khi mất Elasticsearch volume, đổi embedding model/revision hoặc chủ động tạo generation mới.
