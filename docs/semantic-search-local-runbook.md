# Chạy semantic search local từ đầu đến cuối

> Cập nhật 12/11/2026. Config `dev` được ghi thẳng trong `application.yml` / `application-dev.yml` (không còn đọc biến môi trường `MATERIAL_SEARCH_*`, `MATERIAL_CDC_NORMALIZER_ENABLED`...). Default `dev`: `HYBRID`, indexer bật, `physical-index: material-goods-v1-000003`. Muốn override tạm cho một lần chạy thì truyền **Program arguments** dạng `--material-matching.search.mode=LEGACY`. Xem [evidence hiện trạng](README.md).

BE nghiệp vụ ở `9000` chạy độc lập. Tài liệu này thiết lập Matching Engine `8084`/gRPC `9095` và semantic index lần đầu.

## Flow tổng

```text
Dữ liệu đã có trong SQL Server
    -> full reindex đọc trực tiếp DB (chạy thủ công một lần)
    -> TEI embedding 8093
    -> Elasticsearch generation 000003

Thay đổi mới trong SQL Server (sau đó, realtime)
    -> SQL Server CDC (transaction log)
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

Full reindex xử lý dữ liệu đang có sẵn trong DB. CDC chỉ đồng bộ create/update/delete phát sinh từ lúc connector chạy, nên **connector phải chạy trước reindex**. `HYBRID` lỗi sẽ fallback toàn request; hybrid trả rỗng cho riêng một mô tả thì chỉ mô tả đó chạy legacy. Query embedding lỗi có thể phục vụ Elasticsearch lexical-only; reranker lỗi giữ ranking trước rerank.

Nguồn SQL Server (khai báo ở `infra/kafka/connectors/sources.json`, khớp datasource trong `application-dev.yml`):

| Source | Routing key | Host | Database | Connector |
|---|---|---|---|---|
| `eb99-gr1` | `133_1`, `200_1` | `10.110.122.62` | `EB99_GR1` | `material-goods-eb99-gr1-local-v2` |
| `eb99-gr2` | `133_2`, `200_2` | `10.110.122.63` | `EB99_GR2` | `material-goods-eb99-gr2-local-v2` |

## A. Thiết lập lần đầu

Ví dụ dùng generation `000003`. Luôn reindex vào **generation mới chưa phục vụ** (không reindex đè generation đang dùng: reindex chỉ upsert hàng đang active với version 1, nên hàng đã xóa trong DB vẫn còn lại và doc đã qua CDC không bị ghi đè). Khi đổi generation, sửa cùng giá trị ở `material-matching.search.physical-index` trong `application-dev.yml` — lúc khởi động indexer đưa write alias về đúng index này.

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

### 2. Bootstrap Kafka topic

Chạy một lần (idempotent, tạo cả schema-history topic `-v2`):

```powershell
.\infra\kafka\scripts\bootstrap-topics.ps1
.\infra\kafka\scripts\test-infrastructure.ps1
```

Không cần `bootstrap-index.ps1`: full reindex ở bước 6 tự tạo generation mới và write alias.

### 3. Kiểm tra CDC và đăng ký connector

Host đã có sẵn trong `sources.json`; chỉ cần khai báo tài khoản SQL (dùng tài khoản của datasource tương ứng trong `application-dev.yml`):

```powershell
$env:MATERIAL_CDC_GR1_DB_USER='<sql-user>'
$env:MATERIAL_CDC_GR1_DB_PASSWORD='<sql-password>'
$env:MATERIAL_CDC_GR2_DB_USER='<sql-user>'
$env:MATERIAL_CDC_GR2_DB_PASSWORD='<sql-password>'
```

Muốn trỏ tạm sang host khác thì đặt thêm `$env:MATERIAL_CDC_GRx_DB_HOST`.

Nếu source DB chưa bật CDC cho `MaterialGoods`, `MaterialGoodsConvertUnit`, `Unit`, `MaterialAlias` (`test-source-cdc.ps1` sẽ báo), khai báo admin credential rồi chạy một lần:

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
.\infra\kafka\scripts\register-sqlserver-connector.ps1 -WhatIf   # xem trước
.\infra\kafka\scripts\register-sqlserver-connector.ps1
.\infra\kafka\scripts\test-connector-status.ps1
```

Yêu cầu: cả hai connector `-v2` và task đều `RUNNING`. Script tự xóa connector cũ không hậu tố (`material-goods-eb99-grX-local`) nếu còn.

Vì sao cần: connector đọc transaction log và đẩy thay đổi vào raw Kafka topic. Sau khi đăng ký, connector tự chạy lại cùng Kafka Connect; không cần đăng ký mỗi ngày.

### 4. Chỉ khi gặp stale offset hoặc đổi node SQL Server

**Đổi node SQL Server** (offset cũ lưu LSN của server trước, task `FAILED` với `Unable to get last available log position`): trong `sources.json` đổi `databaseHost`, tăng hậu tố `connectorName` + `schemaHistoryTopic` (`-v2` → `-v3`), đưa tên cũ vào `retiredConnectorNames`, rồi chạy lại bước 2–3 và full reindex vào generation mới (bước 5–7).

**Stale offset trên cùng node** — lỗi chứa `change stream ... is no longer available`:

```powershell
$connectUrl = 'http://localhost:8083'
$connectors = @(
    'material-goods-eb99-gr1-local-v2',
    'material-goods-eb99-gr2-local-v2'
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

Vì sao cần: SQL Server đã dọn transaction log tại offset cũ (job `cdc.<DB>_cleanup` giữ **3 ngày** — connector chết lâu hơn thế là mất thay đổi). Reset offset bỏ qua các thay đổi trong khoảng gián đoạn; sau reset phải full reindex vào generation mới trước khi phục vụ hybrid trở lại.

### 5. Chạy Matching Engine bằng IDE ở chế độ bootstrap

Run Configuration:

- Active profile: `dev`.
- Working directory: `D:\Work\MaterialGoodsMatchingEngine`.
- Xóa các environment variable cũ (`MATERIAL_SEARCH_*`, `MATERIAL_CDC_*`) khỏi Run Configuration — chúng không còn tác dụng, để lại dễ gây hiểu nhầm.
- **Program arguments** (chỉ cho lần bootstrap này):

```text
--material-matching.search.mode=LEGACY --material-matching.search.indexer.enabled=false
```

Normalizer, embedding `tei`, evaluation tắt... đã đúng theo default `dev`, không cần đặt thêm.

Bấm Run/Debug một lần và giữ process chạy. Trong console phải có:

```text
Started CDC normalizer ...
```

Vì sao cần:

- Normalizer giữ toàn bộ thay đổi xảy ra trong lúc scan DB vào dirty topic.
- `LEGACY` tránh phục vụ semantic khi read alias chưa trỏ tới generation mới.
- Indexer IDE tắt để process full reindex là consumer duy nhất của dirty topic và kiểm soát generation/alias.

### 6. Chạy full reindex bằng PowerShell

Giữ IDE đang chạy, **không bấm Run/Build lại trong IDE** khi script đang compile (IDE và Maven cùng ghi `target/` sẽ làm mất class protobuf, lỗi `package vn.softdreams.grpc.materialmatching does not exist`). Mở PowerShell khác:

```powershell
cd D:\Work\MaterialGoodsMatchingEngine
```

Chạy dry-run:

```powershell
.\infra\elasticsearch\scripts\run-full-reindex.ps1 `
    -PhysicalIndex material-goods-v1-000003
```

Dry-run khởi động application rồi thoát mà không gọi full scan hoặc switch alias; không phải kiểm chứng hoàn chỉnh quyền SQL, coverage hay L1 barrier. Sau khi xác nhận dependency/credential, chạy thật:

```powershell
.\infra\elasticsearch\scripts\run-full-reindex.ps1 `
    -PhysicalIndex material-goods-v1-000003 `
    -Execute
```

Process tạm sẽ:

1. Tạo generation `000003` và switch write alias sang đó.
2. Chụp Kafka offset `L0`.
3. Scan dữ liệu hiện hữu từ GR1 và GR2.
4. Tạo embedding bằng TEI `8093`.
5. Bulk index vào Elasticsearch.
6. Chụp `L1` và chờ indexer bắt kịp thay đổi phát sinh trong lúc scan.
7. Switch read alias và ghi watermark `READY`.

Xem tiến độ ngay trong terminal chạy script qua log:

```text
Full reindex source=... cursor=... activeIndexed=...
Full reindex READY index=material-goods-v1-000003 ...
```

Nếu lỗi compile protobuf như trên: dừng IDE, chạy `mvn clean compile`, rồi làm lại từ bước 5.

Vì sao cần: Debezium dùng `snapshot.mode=no_data`, nên dữ liệu đã tồn tại trước khi connector chạy phải được backfill bằng full DB scan.

### 7. Xác nhận reindex hoàn tất

```powershell
Get-Content .\target\full-reindex-watermark.json
Invoke-RestMethod 'http://localhost:9200/_cat/aliases/material-goods-*?format=json'
Invoke-RestMethod 'http://localhost:9200/material-goods-read-v1/_count'
```

Chỉ chuyển sang `HYBRID` khi:

- Watermark có `"status": "READY"`.
- Cả `material-goods-read-v1` và `material-goods-write-v1` trỏ tới `material-goods-v1-000003`.
- Document count lớn hơn `0` và khớp xấp xỉ số `MaterialGoods` active trong DB (đối chiếu theo company nếu cần: `material-goods-read-v1/_count?q=companyId:<company-id>`).

### 8. Chuyển Matching Engine sang HYBRID

Dừng process IDE, **xóa Program arguments** của bước 5 rồi Run/Debug lại. Default `dev` đã là cấu hình runtime cuối cùng: `HYBRID`, indexer + normalizer bật, attributes/reranker bật, evaluation tắt, `physical-index: material-goods-v1-000003`.

Sau khi JVM lên:

- Normalizer chuyển raw CDC thành dirty event.
- Indexer cập nhật Elasticsearch liên tục.
- Query chạy BM25 + vector embedding + attribute validation + reranker.
- BE `9000` nhận kết quả qua gRPC `9095`.

Generation cũ (`000002`) giữ lại để rollback (trỏ read alias về lại); khi ổn định thì xóa.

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

Yêu cầu: `enabled=true`, `mode=HYBRID`, `physicalIndex=material-goods-v1-000003`, provider `tei`, attributes/reranker/indexer bật và gRPC `9095` mở. Sau đó gọi lại API qua BE `9000`.

Lưu ý: `ElasticsearchMaterialStore.isReadAliasReady()` chỉ kiểm tra alias tồn tại, không đọc watermark hoặc kiểm tra coverage/model/freshness. Kiểm tra ở bước 7 là điều kiện vận hành riêng, không phải bảo đảm tự động của mọi request. `/management/health/readiness` cũng không bao gồm toàn bộ Kafka/TEI/Elasticsearch.

## B. Những lần chạy sau

Nếu Docker volume và index `000003` vẫn còn, chỉ cần:

```powershell
cd D:\Work\MaterialGoodsMatchingEngine

.\infra\elasticsearch\scripts\start.ps1
.\infra\kafka\scripts\start.ps1
.\infra\tei\scripts\start.ps1
.\infra\kafka\scripts\test-connector-status.ps1
```

Sau đó bấm Run/Debug IDE với profile `dev`, không Program arguments.

Không cần chạy lại bootstrap, đăng ký connector, reset offset hoặc full reindex: index tự cập nhật theo transaction log. **Phải** kiểm tra `test-connector-status.ps1` mỗi lần — connector `FAILED` không làm engine lỗi, chỉ làm index đứng yên. Chỉ full reindex lại (vào generation mới) khi: mất Elasticsearch volume, đổi embedding model/revision, đổi node SQL Server, hoặc connector đã ngừng lâu hơn thời gian giữ CDC (3 ngày).
