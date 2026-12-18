# Elasticsearch / Kibana local — Security setup

> Chỉ dành cho môi trường **local** (docker trên máy dev). Không dùng cấu hình, mật khẩu hay cách làm này cho test/prod.

## 1. Cấu hình sau khi thay đổi

| Thành phần | Giá trị |
|---|---|
| Phiên bản | Elasticsearch / Kibana 8.19.20, single-node |
| `xpack.security.enabled` | `true`: mọi request phải xác thực, ẩn danh nhận 401 |
| TLS (HTTP + transport) | **Tắt**: basic auth đi qua HTTP thường (xem mục 13) |
| Enrollment | Tắt |
| Port | `127.0.0.1:9200` (ES), `127.0.0.1:5601` (Kibana): chỉ truy cập từ chính máy này |
| License | Basic (miễn phí) |
| Kibana → ES | Đăng nhập bằng user `kibana_system` |
| Khởi tạo tài khoản | Service `setup` (chạy một lần mỗi lần `up`, chạy lại nhiều lần vẫn cho cùng kết quả): [scripts/setup-security.sh](scripts/setup-security.sh) |
| Healthcheck ES | Gọi `_cluster/health` kèm xác thực `elastic`. Nhận 200 hoặc 401 đều coi là node đã lên, để lỗi lệch mật khẩu được báo ở `setup`/`start.ps1` thay vì treo ở healthcheck |
| Healthcheck Kibana | `GET /` trả `302` (chuyển sang trang login) |

Thứ tự khởi động: `elasticsearch` (healthy) → `setup` (thành công) → `kibana`.

## 2. URL

- Elasticsearch: http://localhost:9200
- Kibana: http://localhost:5601

## 3. Tài khoản

| User | Dùng cho | Quyền |
|---|---|---|
| `elastic` | Đăng nhập Kibana, chạy lệnh quản trị | Superuser (built-in) |
| `kibana_system` | Kibana dùng để nói chuyện với ES. **Không đăng nhập UI bằng user này** | Role built-in `kibana_system` |
| `material_matching_app` | Material Matching Engine (profile `local`), script tạo index, test benchmark/live | Role `material_matching_app`: cluster `monitor`; `all` trên index `material-goods-*`. Không có quyền với index khác hay với security |

Role và user của Engine được tạo hoặc cập nhật mỗi lần `setup` chạy, nên đổi role trong `setup-security.sh` rồi `up` lại là được áp dụng.

## 4. Nơi lưu mật khẩu và key

Theo convention của team, mật khẩu được **ghi thẳng trong cấu hình** (không tách ra `.env`). Chỉ có một nguồn duy nhất:

| Thông tin | Nơi khai báo |
|---|---|
| Mật khẩu `elastic`, `kibana_system`, `material_matching_app` | [docker-compose.yml](docker-compose.yml), khối `x-local-credentials` (`ELASTIC_PASSWORD` còn được lặp ở service `elasticsearch`, `KIBANA_PASSWORD` ở service `kibana`) |
| Encryption key của Kibana (`XPACK_*_ENCRYPTIONKEY`) | [docker-compose.yml](docker-compose.yml), service `kibana` |
| Tài khoản Engine khi chạy local | [application-local.yml](../../src/main/resources/config/application-local.yml) (`material-matching.search.username/password`) |
| Tài khoản cho test live | [LocalElasticsearch.java](../../src/test/java/vn/softdreams/materialmatchingservice/benchmark/LocalElasticsearch.java) (ghi đè bằng `-Des.username`, `-Des.password`) |
| Script PowerShell | Đọc mật khẩu từ `docker-compose.yml` qua [scripts/es-common.ps1](scripts/es-common.ps1); không lặp lại giá trị |
| API key | Không tạo. Engine dùng user/password. Code có hỗ trợ `api-key` (xem mục 9) |

Trong ES, mật khẩu được lưu ở index hệ thống `.security`, nằm trong volume `material-goods-search-local_elasticsearch-data`.

## 5. Biến môi trường

Không bắt buộc biến nào. `.env` (hoặc `.env.example`) chỉ chứa `ELASTIC_VERSION`, `ELASTICSEARCH_HOST_PORT`, `KIBANA_HOST_PORT`, `ELASTICSEARCH_HEAP`.

Engine không đọc biến môi trường: tài khoản ES được ghi thẳng trong file profile (`material-matching.search.username` / `password` / `api-key` / `ca-certificate`).

## 6. Khởi động, dừng, restart

```powershell
.\infra\elasticsearch\scripts\start.ps1     # khởi động / restart; tự kiểm tra đăng nhập
.\infra\elasticsearch\scripts\stop.ps1      # dừng, GIỮ volume
.\infra\elasticsearch\scripts\test-infrastructure.ps1   # chỉ kiểm tra
```

`start.ps1` làm lần lượt:
1. Khởi động `elasticsearch`.
2. Nếu mật khẩu `elastic` trong ES lệch với `docker-compose.yml`: tự reset bằng `elasticsearch-reset-password`, rồi đặt lại đúng giá trị trong compose.
3. `up` toàn bộ stack (`setup` chạy lại, sau đó Kibana).
4. Kiểm tra: ES healthy; request ẩn danh nhận 401; đăng nhập được bằng cả 3 user; `material_matching_app` **không** gọi được API security (nhận 403); Kibana `available`/`degraded`.

Có thể dùng `docker compose up -d` trực tiếp (setup vẫn tự chạy), nhưng khi đó không có bước tự sửa lệch mật khẩu ở (2).

**Không bao giờ dùng `docker compose down -v`**: lệnh này xóa volume, tức là mất toàn bộ index và tài khoản.

## 7. Đăng nhập Kibana

Mở http://localhost:5601 rồi đăng nhập bằng user `elastic`, mật khẩu là `ELASTIC_PASSWORD` trong `docker-compose.yml`. Dev Tools (`material-goods-queries.http`) dùng luôn phiên đăng nhập này.

## 8. Gọi Elasticsearch API có xác thực

```powershell
# PowerShell, dùng helper (đọc mật khẩu từ docker-compose.yml)
. .\infra\elasticsearch\scripts\es-common.ps1
Invoke-RestMethod http://localhost:9200/_cluster/health -Headers (Get-LocalEsAuthHeader -Account app)
```
```bash
# curl
curl -u material_matching_app:<MATERIAL_SEARCH_ES_PASSWORD> http://localhost:9200/_cat/indices/material-goods-*?v
curl -u elastic:<ELASTIC_PASSWORD> http://localhost:9200/_security/_authenticate
```
Engine: chỉ cần chạy bằng profile `local` (mặc định). Test live: không cần tham số; muốn dùng tài khoản khác thì truyền `-Des.username=... -Des.password=...`.

## 9. Đổi hoặc reset mật khẩu

1. Sửa giá trị trong `docker-compose.yml` (khối `x-local-credentials`, cộng với giá trị lặp ở service `elasticsearch`/`kibana`). Nếu đổi mật khẩu của Engine, sửa thêm `application-local.yml` và `LocalElasticsearch.java`.
2. Chạy `start.ps1`. Service `setup` sẽ đặt lại mật khẩu cho `elastic`, `kibana_system` và `material_matching_app` theo giá trị mới. Nếu ES vẫn giữ mật khẩu `elastic` cũ, `start.ps1` tự reset.

Reset tay khi cần (ví dụ không còn biết mật khẩu nào):
```powershell
docker compose -f infra/elasticsearch/docker-compose.yml exec elasticsearch bin/elasticsearch-reset-password -u elastic -b -s
```
Lệnh này in ra một mật khẩu ngẫu nhiên. Sau đó chạy `start.ps1` để đưa mật khẩu về giá trị trong compose.

Muốn chuyển Engine sang API key: dùng `elastic` gọi `POST /_security/api_key` với `role_descriptors` giống role `material_matching_app`, rồi đặt `material-matching.search.api-key` trong file profile. API key được ưu tiên hơn user/password.

## 10. Dựng lại khi volume bị xóa

Chỉ cần chạy `start.ps1`. Volume trống thì ES lấy `ELASTIC_PASSWORD` làm mật khẩu ban đầu; `setup` tạo lại `kibana_system`, role và user của Engine. Sau đó dựng lại dữ liệu:
```powershell
.\infra\elasticsearch\scripts\bootstrap-index.ps1      # tạo index + write alias (dùng tài khoản Engine)
.\infra\elasticsearch\scripts\run-full-reindex.ps1 -Execute
```
Saved object của Kibana (dashboard, data view) cũng mất theo volume, vì chúng lưu trong ES.

## 11. Lỗi thường gặp

| Triệu chứng | Nguyên nhân | Cách xử lý |
|---|---|---|
| Kibana: `missing authentication credentials` | Kibana không có user/password (cấu hình cũ) | Dùng compose hiện tại (`ELASTICSEARCH_USERNAME=kibana_system`), chạy `start.ps1` |
| Kibana: `unable to authenticate user [kibana_system]` | `setup` chưa chạy hoặc chạy lỗi | `docker compose logs setup`, rồi chạy `start.ps1` |
| `setup` thoát với mã 3 (`password drift`) | Mật khẩu `elastic` trong ES khác giá trị trong compose | `start.ps1` tự sửa; hoặc làm theo phần reset tay ở mục 9 |
| `ECONNREFUSED ...:9200` trong log Kibana | ES đang khởi động hoặc restart | Tạm thời, tự hết sau khi ES healthy. Nếu kéo dài: `docker compose logs elasticsearch` (heap, disk watermark) |
| Engine: `security_exception` / 401 | Profile không phải `local`, hoặc sai mật khẩu | Kiểm tra `application-local.yml`; `ElasticsearchFailureAnalyzer` in sẵn gợi ý |
| 403 khi Engine dùng index không bắt đầu bằng `material-goods-` | Role chỉ cho phép `material-goods-*` | Đặt tên index theo pattern này, hoặc mở rộng role trong `setup-security.sh` |
| `Current license is non-compliant for query rules`, lỗi AI Assistant | License Basic không có các tính năng này | Bình thường; không ảnh hưởng tìm kiếm. Không cần xử lý |
| `Session cookies ... insecure connections` | Kibana chạy HTTP | Bình thường với local |
| `Email connector not specified`, cảnh báo OpenSSL/Chromium sandbox | Cảnh báo môi trường | Bỏ qua được |
| `no handler found for /_security/...` | Security đang tắt (cấu hình cũ) | Hết khi `xpack.security.enabled=true` |
| `setup-security.sh: $'\r': command not found` | Script bị checkout với CRLF | `.gitattributes` đã ép `*.sh` dùng LF; chạy `git checkout -- infra/elasticsearch/scripts/setup-security.sh` |
| Mount `setup-security.sh` lỗi `not a directory` | File bị thiếu, Docker tạo thư mục cùng tên | Khôi phục file script từ Git. `start.ps1` kiểm tra file trước khi khởi động; compose không tự tạo đường dẫn mount bị thiếu |
| ES đã bật security nhưng Kibana `/login` trả 401 | Kibana còn giữ trạng thái security trước khi ES restart | Chạy `start.ps1`; script khởi động lại Kibana sau khi setup tài khoản thành công |

## 12. Rollback (không mất dữ liệu)

Index và dữ liệu không phụ thuộc vào security. Muốn quay lại chế độ không xác thực:
1. Trong `docker-compose.yml`, đặt `xpack.security.enabled: "false"`, bỏ service `setup`, bỏ `ELASTICSEARCH_USERNAME/PASSWORD` của Kibana, và cho Kibana `depends_on: elasticsearch (service_healthy)`. Healthcheck ES đổi về `curl -fsS http://localhost:9200/_cluster/health?wait_for_status=yellow`.
2. `docker compose up -d` (**không** dùng `-v`).
3. Bỏ `username/password` trong `application-local.yml` (giữ lại cũng không sao: ES không bật security sẽ bỏ qua header).

User và role vẫn nằm trong `.security`. Khi bật lại security, các tài khoản này dùng lại được ngay.

## 13. Giới hạn và lưu ý cho local

- Mật khẩu nằm trong file được commit, nên **chỉ hợp lệ cho local**. Không dùng lại cho test/prod.
- Không có TLS: basic auth truyền dạng gần như plaintext qua HTTP. Chấp nhận được vì port chỉ bind `127.0.0.1`.
- Encryption key của Kibana đã nằm trong git history. Đừng đổi `XPACK_ENCRYPTEDSAVEDOBJECTS_ENCRYPTIONKEY` nếu không cấu hình `decryptionOnlyKeys`, vì các saved object đã mã hóa sẽ không đọc được nữa.
- License Basic: không có Query Rules, AI Assistant, Fleet nâng cao. Bật security không thay đổi điều này.
- Single node: không có replica, cluster ở trạng thái `yellow` là bình thường.

## 14. Kết quả kiểm thử

Kiểm tra local ngày 17/12/2026: Elasticsearch 8.19.20 bật security; truy cập ẩn danh trả 401;
đăng nhập thành công với `elastic`, `kibana_system`, `material_matching_app`.
Tài khoản Engine tìm qua `material-goods-read-v1` thành công và bị từ chối API quản trị security (403).
Setup thoát mã 0; sau khi restart Kibana, trang `/login` trả 200. Giữ nguyên UUID của cả 16 index có trước khi bật security.
