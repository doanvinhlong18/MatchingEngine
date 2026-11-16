# Kafka local — Material Goods Matching

Hạ tầng local của `MaterialGoodsMatchingEngine`; không dùng bootstrap server, credential hoặc topic production.

## Thành phần

- Kafka broker/Connect runtime `4.0.2`, KRaft combined node, persistent volume.
- Debezium SQL Server plugin `3.2.6.Final` đã pin checksum.
- Kafka Connect REST: `http://localhost:8083`.
- Kafka UI `v1.5.0`: `http://localhost:8081`.
- Hai source SQL Server được khai báo tại `connectors/sources.json`:

  | Source | Database | Connector | Prefix |
  |---|---|---|---|
  | `eb99-gr1` | `EB99_GR1` | `material-goods-eb99-gr1-local-v2` | `cdc.eb99-gr1` |
  | `eb99-gr2` | `EB99_GR2` | `material-goods-eb99-gr2-local-v2` | `cdc.eb99-gr2` |

Mỗi connector capture raw envelope của `MaterialGoods`, `MaterialGoodsConvertUnit`, `Unit` và `MaterialAlias`. Cấu hình dùng `snapshot.mode=no_data`, có transaction metadata và không phát tombstone sau delete.

Host SQL Server mặc định nằm ở `databaseHost` trong `sources.json` (GR1 `10.110.122.62`, GR2 `10.110.122.63`); `MATERIAL_CDC_GRx_DB_HOST` vẫn override được.

### Chuyển SQL Server sang node mới

Offset của Debezium lưu LSN của server cũ; LSN đó không tồn tại trên node mới nên task sẽ `FAILED` với `Unable to get last available log position`. Vì vậy mỗi lần đổi node phải đổi `connectorName` + `schemaHistoryTopic` (hậu tố `-vN`) và đưa tên cũ vào `retiredConnectorNames`; giữ nguyên `topicPrefix` để normalizer tiếp tục đọc cùng topic `cdc.*`.

```powershell
.\infra\kafka\scripts\bootstrap-topics.ps1            # tạo schemahistory.*-v2
.\infra\kafka\scripts\test-source-cdc.ps1             # node mới đã bật CDC cho 4 bảng
.\infra\kafka\scripts\register-sqlserver-connector.ps1 -WhatIf   # xem trước: xóa connector cũ, tạo connector mới
.\infra\kafka\scripts\register-sqlserver-connector.ps1
.\infra\kafka\scripts\test-connector-status.ps1
```

`snapshot.mode=no_data` chỉ bắt thay đổi kể từ lúc connector mới chạy; mọi thay đổi trong khoảng connector cũ bị lỗi **không** được bù. Sau khi connector mới `RUNNING`, chạy full reindex Elasticsearch (`material-matching.search.reindex.enabled=true`, `execute=true`) để đồng bộ lại index.

## Khởi động và kiểm tra Kafka

Docker Desktop/Engine phải đang chạy.

```powershell
cd D:\Work\MaterialGoodsMatchingEngine\infra\kafka
.\scripts\start.ps1
.\scripts\bootstrap-topics.ps1
.\scripts\test-infrastructure.ps1
```

Topic bootstrap idempotent. Broker tắt auto topic creation. Nếu volume cũ từng chạy Phase 2.2a, các topic `cdc.local.*` cũ có thể vẫn còn nhưng không còn được bootstrap hay dùng bởi connector mới.

Schema-history topics bắt buộc dùng một partition và `cleanup.policy=delete`; không đổi sang compaction vì Debezium có thể ghi schema-history record với null key.

## Credential non-production

Không commit credential vào `.env`, JSON hoặc PowerShell. Khai báo trong process environment hoặc secret store:

```powershell
# Thay GR1 bằng GR2 cho source còn lại.
$env:MATERIAL_CDC_GR1_DB_HOST = 'host.docker.internal'
$env:MATERIAL_CDC_GR1_DB_PORT = '1433'
$env:MATERIAL_CDC_GR1_SQLCMD_HOST = 'localhost' # optional; mặc định dùng DB_HOST
$env:MATERIAL_CDC_GR1_SQLCMD_PORT = '1433'      # optional; mặc định dùng DB_PORT
$env:MATERIAL_CDC_GR1_DB_USER = 'dedicated_cdc_reader'
$env:MATERIAL_CDC_GR1_DB_PASSWORD = '...'
$env:MATERIAL_CDC_GR1_DB_LOGIN = 'dedicated_cdc_login' # bỏ qua nếu trùng DB_USER

# Chỉ dùng để enable CDC/grant/preflight; không đưa vào connector.
$env:MATERIAL_CDC_GR1_ADMIN_USER = 'cdc_setup_admin'
$env:MATERIAL_CDC_GR1_ADMIN_PASSWORD = '...'

# Chỉ dùng trên synthetic tenant để chạy probe c/u/d.
$env:MATERIAL_CDC_GR1_PROBE_USER = 'cdc_probe_writer'
$env:MATERIAL_CDC_GR1_PROBE_PASSWORD = '...'

$env:CDC_TEST_COMPANY_ID = 'UUID-CUA-TENANT-TEST-RIENG'
```

SQL login cho CDC phải được DBA tạo trước. Repository không có script tạo login/password. Script chỉ tạo database user từ login có sẵn và cấp `VIEW SERVER STATE` để Debezium kiểm tra SQL Server Agent, cùng `CONNECT`, `VIEW DATABASE STATE`, `SELECT` trên schema `cdc` và bốn bảng nguồn.

## Enable và preflight CDC

Chạy cho cả hai source, hoặc thêm `-SourceId eb99-gr1` để giới hạn một source:

```powershell
.\scripts\configure-source-cdc.ps1
.\scripts\test-source-cdc.ps1
```

`configure-source-cdc.ps1` cần credential admin vì có thay đổi database. `test-source-cdc.ps1` chỉ dùng dedicated reader (`DB_USER/DB_PASSWORD`) và không yêu cầu admin.

Preflight kiểm tra:

- SQL Server Agent đang `Running`.
- Database-level CDC đã bật.
- Đủ bốn bảng và mỗi bảng có primary key.
- Table-level CDC đã bật với `supports_net_changes=0`.
- Dedicated reader có đủ quyền.

Nếu `MaterialAlias` chưa migrate, script dừng trước khi enable bất kỳ table nào. Áp migration idempotent
`dbchangelog/table/MaterialAlias/MaterialAlias.sql` từ repository BE trước, trên từng database nguồn,
rồi mới chạy lại `configure-source-cdc.ps1`. Kafka infra không tự tạo bảng nghiệp vụ. Không có script
disable/xóa CDC.

## Đăng ký connector

```powershell
.\scripts\register-sqlserver-connector.ps1
.\scripts\test-connector-status.ps1
```

Registration dùng idempotent `PUT`, kiểm tra plugin và chờ connector cùng toàn bộ task đạt `RUNNING`. Có thể dùng `-SourceId eb99-gr1` để rollout GR1 trước rồi mới GR2.

Raw topics có database segment đúng format Debezium:

```text
cdc.eb99-gr1.EB99_GR1.dbo.MaterialGoods
cdc.eb99-gr1.EB99_GR1.dbo.MaterialGoodsConvertUnit
cdc.eb99-gr1.EB99_GR1.dbo.Unit
cdc.eb99-gr1.EB99_GR1.dbo.MaterialAlias
cdc.eb99-gr2.EB99_GR2.dbo.MaterialGoods
cdc.eb99-gr2.EB99_GR2.dbo.MaterialGoodsConvertUnit
cdc.eb99-gr2.EB99_GR2.dbo.Unit
cdc.eb99-gr2.EB99_GR2.dbo.MaterialAlias
```

Do broker tắt auto-create, bootstrap còn tạo `cdc.<source>.transaction` và `__debezium-heartbeat.cdc.<source>` cho transaction boundary và heartbeat của Debezium.

## Probe create/update/delete

Probe chỉ ghi UUID do lần chạy sinh ra, prefix `CDC_PROBE_` và synthetic company đã cung cấp. Mọi row được xóa bằng đúng ID; nếu lỗi giữa chừng, script thử exact-ID cleanup.

```powershell
.\scripts\run-cdc-probe.ps1 -SourceId eb99-gr1 -VerifyEvents
.\scripts\run-cdc-probe.ps1 -SourceId eb99-gr2 -VerifyEvents
```

`-VerifyEvents` yêu cầu mỗi bảng có đủ `c/u/d`, đúng `before/after`, `change_lsn`, `commit_lsn` và transaction ID. Có thể xem raw metadata thủ công:

```powershell
.\scripts\consume-cdc-events.ps1 -SourceId eb99-gr1 -Table MaterialGoods -FromBeginning
```

## Chạy `material-change-normalizer-v1`

Đối chiếu 14/10/2026: normalizer mặc định tắt trong `application.yml` nhưng profile `dev` bật sẵn; runtime dùng trực tiếp `kafka-clients:4.0.2`. Dev cũng bật HYBRID/TEI/indexer, nên khi chỉ kiểm tra normalizer hãy chủ động override mode và indexer như dưới đây. Kafka Connect dùng cổng `8083`; Matching Engine dev HTTP `8084`, gRPC `9095`.

```powershell
cd D:\Work\MaterialGoodsMatchingEngine
$env:SPRING_PROFILES_ACTIVE = 'dev'
$env:MATERIAL_CDC_NORMALIZER_ENABLED = 'true'
$env:MATERIAL_SEARCH_MODE = 'LEGACY'
$env:MATERIAL_SEARCH_INDEXER_ENABLED = 'false'
$env:MATERIAL_SEARCH_EVALUATION_ENABLED = 'false'
mvn spring-boot:run
```

Consumer group raw là `material-change-normalizer-v1`; group retry là `material-change-normalizer-retry-v1`. Chạy staged probe ở terminal khác để row tồn tại đủ lâu cho ConvertUnit lookup và Unit fan-out, sau đó script vẫn exact-ID cleanup:

```powershell
.\infra\kafka\scripts\run-cdc-probe.ps1 `
  -SourceId eb99-gr1,eb99-gr2 `
  -HoldSeconds 30 `
  -VerifyEvents `
  -VerifyNormalizerEvents
```

`material-change-normalizer-dlq-v1` có `retention.ms=-1`. Replay luôn dry-run nếu không có `-Execute`; có thể lọc theo source/topic/partition/offset:

```powershell
.\infra\kafka\scripts\replay-normalizer-dlq.ps1 -SourceId eb99-gr1 -MaxMessages 100
.\infra\kafka\scripts\replay-normalizer-dlq.ps1 -Topic cdc.eb99-gr1.EB99_GR1.dbo.MaterialGoods -Partition 0 -Offset 42 -Execute
```

Commit rule là `dirty ACK` hoặc `retry ACK` hoặc `poison DLQ ACK` rồi mới commit source offset. Transient error không vào DLQ; sau ba retry nhanh sẽ đi `1m → 10m → 1h`, và tầng 1h tiếp tục quay vòng. Unknown/programming exception tạo diagnostic copy, pause partition và không commit. Không log toàn bộ raw payload.

## Dừng và xử lý sự cố

```powershell
.\scripts\stop.ps1
```

Lệnh trên giữ named volume. Không chạy `docker compose down -v` trừ khi chủ động muốn xóa toàn bộ Kafka local data.

`no_data` chỉ capture thay đổi sau khi connector bắt đầu; dữ liệu có sẵn cần full reindex. Repository hiện có normalizer, search indexer, retry/DLQ và reindex coordinator. `MaterialAlias` đi vào `material-alias-dirty-v1`, không làm dirty toàn bộ catalog. `MaterialGoodsMappingHistory` được RPC feedback ghi riêng; không nằm trong CDC catalog pipeline, cũng chưa được dùng để tự học ranking Phase 4/5.

Xem [local runbook](../../docs/semantic-search-local-runbook.md) cho full reindex/alias và [hiện trạng/evidence](../../docs/README.md) để phân biệt local với staged/production.
