# Kafka local — Material Goods Matching

Hạ tầng này dành riêng cho local development của `MaterialGoodsMatchingEngine`. Không dùng bootstrap server, credential hoặc topic production.

## Phiên bản đã pin

- Apache Kafka broker: `4.0.2`, KRaft mode.
- Kafka Connect runtime: custom image dựa trên `apache/kafka:4.0.2`.
- Debezium SQL Server plugin: `3.2.6.Final`, archive được kiểm tra SHA-512.
- Kafbat Kafka UI: `v1.5.0`, chạy tại `http://localhost:8081`.
- Debezium SQL Server connector class: `io.debezium.connector.sqlserver.SqlServerConnector`.

Debezium không publish patch-level Connect image `3.2.6.Final`. Vì vậy local image được build từ `apache/kafka:4.0.2` và cài đúng plugin archive `3.2.6.Final` từ Maven Central. Release này được build/test với Kafka Connect và broker 4.0.0; broker và Connect runtime local dùng bản vá 4.0.2 nhưng không đổi minor line.

## Khởi động và smoke test

Yêu cầu Docker Desktop/Engine đang chạy.

```powershell
cd D:\Work\MaterialGoodsMatchingEngine\infra\kafka
.\scripts\start.ps1
.\scripts\test-infrastructure.ps1
```

`start.ps1` dùng `.env` nếu có, nếu không dùng trực tiếp `.env.example`. Topic init chạy idempotently mỗi lần stack khởi động.

Các endpoint local:

- Kafka broker: `localhost:9092`.
- Kafka Connect REST: `http://localhost:8083`.
- Kafka UI: `http://localhost:8081`.

Kiểm tra nhanh:

```powershell
docker compose --env-file .env.example config
docker compose --env-file .env.example ps
Invoke-RestMethod http://localhost:8083/connector-plugins
Invoke-RestMethod http://localhost:8081/actuator/health
Start-Process http://localhost:8081
```

Chạy lại topic bootstrap độc lập:

```powershell
.\scripts\bootstrap-topics.ps1
```

## Kết quả xác minh

Runtime smoke test, restart persistence và version evidence được lưu tại [VERIFICATION.md](VERIFICATION.md).

## Enable SQL Server CDC

Thao tác này thay đổi database test và cần quyền phù hợp. Không chạy trên production từ bộ script local này.

```powershell
sqlcmd -S YOUR_SQL_SERVER -U YOUR_USER -P YOUR_PASSWORD `
  -i .\sql\enable-material-goods-cdc.sql `
  -v DatabaseName="YOUR_DATABASE"
```

SQL Server Agent/capture job phải hoạt động. Script chỉ enable CDC nếu chưa enable và không cung cấp thao tác disable/xóa change table.

## Đăng ký Debezium SQL Server connector

Không ghi password vào `.env` hoặc JSON trong repository. Đặt credential ở process environment rồi chạy registration script:

```powershell
$env:MATERIAL_CDC_DB_HOST = 'host.docker.internal'
$env:MATERIAL_CDC_DB_PORT = '1433'
$env:MATERIAL_CDC_DB_NAME = 'YOUR_DATABASE'
$env:MATERIAL_CDC_DB_USER = 'YOUR_CDC_USER'
$env:MATERIAL_CDC_DB_PASSWORD = 'YOUR_CDC_PASSWORD'

.\scripts\register-sqlserver-connector.ps1
```

Có thể override `MATERIAL_CDC_CONNECTOR_NAME`, `MATERIAL_CDC_TOPIC_PREFIX` và `MATERIAL_CDC_SCHEMA_HISTORY_TOPIC`. Local mặc định dùng `cdc.local` và `schemahistory.material-goods-local`.

Kiểm tra connector:

```powershell
Invoke-RestMethod http://localhost:8083/connectors/material-goods-sqlserver-local/status
```

Debezium phát raw envelope, không unwrap `after`, để normalizer sau này còn operation, transaction và source LSN.

## Dừng và xử lý sự cố

```powershell
.\scripts\stop.ps1
```

Lệnh trên giữ lại named volume `kafka-data`. Không dùng `docker compose down -v` trừ khi chủ động muốn xóa toàn bộ local Kafka data.

Logs và trạng thái:

```powershell
docker compose --env-file .env.example logs kafka connect kafka-ui
docker compose --env-file .env.example ps
```

Nếu Connect không start, kiểm tra `topic-init` đã hoàn thành và cả ba internal topics tồn tại. Nếu connector SQL Server lỗi, kiểm tra CDC, SQL Server Agent, network từ container tới database và quyền đọc CDC change tables.

## Giới hạn Phase 2.2a

- Chỉ local, plaintext trong Docker network cô lập.
- Kafka UI local không bật authentication; không expose ra network dùng chung.
- Chưa phải cấu hình dev/UAT/production.
- Chưa có SASL/SSL, ACL, quota, JMX exporter hoặc dashboard production.
- Chưa có normalizer/indexer consumer.
- Chưa được phép đánh dấu toàn bộ Phase 2.2 hoàn thành.

Tài liệu tham khảo:

- https://kafka.apache.org/40/getting-started/docker/
- https://debezium.io/releases/3.2/release-notes
- https://debezium.io/documentation/reference/3.2/connectors/sqlserver.html
- https://github.com/kafbat/kafka-ui/releases/tag/v1.5.0
