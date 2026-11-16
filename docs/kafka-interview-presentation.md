# Kịch bản trình bày: Luồng Kafka / CDC trong Material Goods Matching Engine

> Tài liệu dùng để trình bày với người phỏng vấn. Xếp theo lớp thời lượng tăng dần —
> chọn lớp phù hợp với mức độ đào sâu của người nghe.

---

## Lớp 1 — Câu mở đầu 30 giây

> "Bài toán là dữ liệu vật tư nằm trong nhiều database SQL Server của khách hàng, còn hệ
> thống tìm kiếm của em chạy trên Elasticsearch. Em cần ES luôn phản ánh DB gần như
> realtime mà không được sửa code nghiệp vụ hiện có và không poll DB. Nên em dựng một
> pipeline CDC qua Kafka: Debezium đọc transaction log của SQL Server, một normalizer
> service chuẩn hoá và fan-out ra event 'material bẩn', rồi một indexer service đọc event
> đó và upsert vào Elasticsearch. Kafka ở giữa đóng vai trò buffer, retry và replay."

Ba từ khoá cần người nghe nhớ: **CDC → normalize/fan-out → index**.

---

## Lớp 2 — Hình vẽ nên vẽ lên bảng

```
 SQL Server        Kafka Connect      Topic RAW          Normalizer        Topic DIRTY        Indexer        Elasticsearch
 EB99_GR1/GR2  →   (Debezium)    →   cdc.<src>.<db>  →  (app, 6 worker) → material-goods- →  (app)      →   index search
 đã bật CDC        đọc txn log        .dbo.<Table>       map + fan-out      dirty-v1           bulk upsert

                                          ↓ lỗi                                ↓ lỗi
                                 retry 1m → 10m → 1h → DLQ           retry 1m → 10m → 1h → DLQ
```

**Mẹo trình bày:** vẽ *luồng chính (đường thẳng) trước*, nói hết happy path, rồi mới vẽ
*nhánh retry/DLQ xuống dưới*. Vẽ lẫn lộn ngay từ đầu sẽ làm người nghe mất mạch.

---

## Lớp 3 — Kịch bản 3 phút, theo 4 nhịp

### Nhịp 1 — Vì sao chọn CDC thay vì polling hay dual-write

"Em có ba lựa chọn: polling bảng theo `ModifiedDate`, dual-write từ application, hoặc CDC.
Polling thì bỏ sót bản ghi bị xoá và tạo tải định kỳ lên DB nghiệp vụ. Dual-write thì phải
sửa code hệ thống hiện hữu và không đảm bảo nhất quán khi ghi ES lỗi. Em chọn CDC vì nó
đọc transaction log, không đụng vào code nghiệp vụ, bắt được cả insert/update/delete, và
có thứ tự theo LSN."

### Nhịp 2 — Phần thú vị nhất: fan-out

> Đây là chỗ nên dừng lại lâu nhất, vì nó cho thấy bạn hiểu domain chứ không chỉ ráp công nghệ.

"Em capture 4 bảng: `MaterialGoods`, `MaterialGoodsConvertUnit`, `Unit`, `MaterialAlias`.
Điểm đáng nói là quan hệ không phải một-một. Khi một bản ghi `Unit` đổi tên, nó có thể làm
'bẩn' hàng nghìn vật tư đang tham chiếu đơn vị đó. Nên `CdcChangeMapper` không map 1 event
RAW thành 1 event dirty, mà truy ngược quan hệ để fan-out ra danh sách material id bị ảnh
hưởng, phân trang 500 bản ghi một lần (`fanout-page-size`) để không nổ bộ nhớ. Nhờ vậy
downstream chỉ cần hiểu một khái niệm duy nhất: 'material id này cần index lại'."

### Nhịp 3 — Vì sao topic dirty là compacted

"Topic `material-goods-dirty-v1` em để `cleanup.policy=compact`, key là material id. Lý do:
một vật tư bị sửa 50 lần trong 10 phút thì em chỉ cần biết 'nó bẩn', không cần giữ đủ 50
event. Compaction giúp topic này mang ngữ nghĩa *trạng thái cần reindex* chứ không phải
*log sự kiện*, giữ dung lượng bị chặn trên và làm việc replay từ đầu trở nên rẻ."

### Nhịp 4 — Xử lý lỗi và đảm bảo đúng đắn

"Em commit offset thủ công sau khi publish thành công, nên ngữ nghĩa là **at-least-once** —
message có thể lặp. Để lặp không gây sai, em dùng **offset Kafka làm external version** khi
upsert vào Elasticsearch. ES sẽ từ chối ghi đè bằng version cũ hơn, nên một event đến trễ
không thể ghi đè kết quả mới hơn. Đó là cách em biến at-least-once thành hiệu quả idempotent
mà không cần exactly-once."

Phân loại lỗi — chỗ này thể hiện tư duy vận hành:

| Loại lỗi | Ví dụ | Cách xử lý |
|---|---|---|
| **Poison message** | JSON hỏng, thiếu field bắt buộc | Đẩy thẳng DLQ + commit offset, để không chặn partition |
| **Lỗi hạ tầng khi publish** | Broker down | `seek` lùi offset, không commit → replay tự nhiên sau reconnect |
| **Lỗi tạm thời** | ES timeout, deadlock | Retry tại chỗ 1s/5s/15s → topic retry 1m → 10m → 1h → DLQ |

Câu chốt: "DLQ có runner replay riêng, mặc định chạy ở chế độ dry-run, phải bật cờ `execute`
mới thực sự bơm lại — để tránh làm hỏng dữ liệu khi thao tác vận hành vội."

---

## Lớp 4 — Chuẩn bị cho câu hỏi đào sâu

### "Nếu Kafka chết thì sao?"

Debezium dừng ở offset cuối trong `__material_goods_connect_offsets`, không mất dữ liệu vì
nguồn sự thật vẫn là transaction log SQL Server. App cũng không commit offset nên replay lại
sau khi khôi phục. Rủi ro thực sự là **CDC retention trong SQL Server hết hạn trước khi Kafka
sống lại** — khi đó phải chạy full reindex, và em có sẵn `FullReindexCoordinator` cho đường đó.

### "Thứ tự message có được đảm bảo không?"

Chỉ trong phạm vi một partition. Vì key là material id nên mọi event của cùng một vật tư luôn
rơi vào cùng partition → thứ tự được giữ cho từng vật tư, đúng mức cần thiết. Thứ tự toàn cục
em không cần và cũng không đánh đổi throughput để lấy.

### "6 worker đọc 6 partition — scale thế nào?"

Giới hạn song song bằng số partition. Hiện 6 partition nên tối đa 6 consumer hữu ích trong
cùng group; muốn scale hơn phải tăng partition. Đây là điểm em cố ý cấu hình được qua biến
môi trường `KAFKA_DEFAULT_PARTITIONS`.

### "Sao không dùng `@KafkaListener` của Spring cho gọn?"

Vì em cần kiểm soát thủ công việc `seek`, `pause`/`resume` partition theo mốc thời gian retry,
và commit offset theo từng record sau khi publish. Abstraction của Spring làm những thao tác
này vòng vo hơn, nên em dùng `KafkaConsumer` thuần trong một `SmartLifecycle` để vòng đời gắn
với Spring context nhưng vẫn giữ toàn quyền điều khiển.

### "Điểm yếu hiện tại của thiết kế là gì?"

> Đừng né câu này, trả lời thẳng sẽ ghi điểm.

- Replication factor đang là 1 vì mới chạy local; production phải nâng lên 3 kèm
  `min.insync.replicas=2`.
- Toàn bộ listener đang là PLAINTEXT; production cần SASL/TLS.
- Chưa có alert tự động trên độ sâu DLQ — mới có metric Micrometer, bước tiếp theo là gắn
  cảnh báo.

---

## Phụ lục A — Bản đồ topic (để tham chiếu nhanh, đừng đọc hết khi trình bày)

| Nhóm | Topic | Cleanup | Ý nghĩa |
|---|---|---|---|
| Connect nội bộ | `__material_goods_connect_{configs,offsets,status}` | compact | State của Kafka Connect |
| Schema history | `schemahistory.material-goods-eb99-grX-local` | delete | Debezium lưu DDL history |
| RAW CDC | `cdc.eb99-grX.EB99_GRX.dbo.{MaterialGoods,MaterialGoodsConvertUnit,Unit,MaterialAlias}` | delete, 7 ngày | Event thô từ DB |
| DIRTY | `material-goods-dirty-v1`, `material-alias-dirty-v1` | **compact**, giữ vĩnh viễn | "Id này bẩn, cần reindex" |
| Retry normalizer | `material-change-normalizer-retry-{1m,10m,1h}-v1` | delete | 3 tầng backoff |
| DLQ normalizer | `material-change-normalizer-dlq-v1` | giữ mãi | Message chết |
| Retry/DLQ indexer | `material-goods-index-retry-{1m,10m,1h}-v1`, `material-goods-index-dlq-v1` | | Tương tự cho chặng ES |
| Smoke test | `material-goods-infra-smoke-v1` | 1h | Test hạ tầng |

Mặc định 6 partition, replication-factor 1 (chỉ hợp môi trường local).

---

## Phụ lục B — Bản đồ code (phòng khi bị hỏi "chỗ đó nằm ở đâu")

| Thành phần | File |
|---|---|
| Hạ tầng local (Kafka KRaft, Connect, kafka-ui) | `infra/kafka/docker-compose.yml` |
| Tạo topic | `infra/kafka/scripts/bootstrap-topics.sh` |
| Consumer normalizer (6 raw + 3 retry worker) | `cdc/CdcNormalizerLifecycle.java` |
| Map + fan-out event CDC | `cdc/CdcChangeMapper.java` |
| Producer ghi dirty/retry/dlq | `cdc/CdcKafkaPublisher.java` |
| Replay DLQ (có dry-run) | `cdc/CdcDlqReplayRunner.java` |
| Consumer indexer + pause/resume retry | `search/MaterialSearchIndexerLifecycle.java` |
| Upsert ES với external version = offset+2 | `search/MaterialSearchIndexerService.java` |
| Đường full reindex | `search/FullReindexCoordinator.java` |
| Cấu hình | `src/main/resources/config/application.yml` (`material-matching.cdc.normalizer`, `material-matching.search.indexer`) |

---

## Phụ lục C — Lưu ý cách nói

Vài điều nhỏ nhưng ảnh hưởng tới cảm nhận của người phỏng vấn:

- **Luôn gắn mỗi lựa chọn kỹ thuật với một lý do nghiệp vụ.** "Em dùng compaction" là mô tả;
  "Em dùng compaction vì một vật tư sửa 50 lần chỉ cần index lại 1 lần" là thiết kế.
- **Chủ động nêu đánh đổi.** Ví dụ: "em chọn at-least-once thay vì exactly-once vì
  exactly-once làm giảm throughput đáng kể, trong khi em có thể đạt idempotent ở tầng ES rẻ
  hơn nhiều."
- **Đừng liệt kê hết 20 topic.** Chỉ nói 3 nhóm: RAW, DIRTY, retry/DLQ. Chi tiết để dành cho
  khi được hỏi.
- **Nếu bị hỏi con số không nhớ chính xác** (retention, partition), nói khoảng và nói nó cấu
  hình được — đừng đoán bừa một con số cụ thể.

---

## Phụ lục D — Thứ tự khởi động khi cần demo

```powershell
infra\kafka\scripts\start.ps1                     # Kafka + Connect + kafka-ui (8081)
infra\kafka\scripts\configure-source-cdc.ps1      # bật CDC trên SQL Server
infra\kafka\scripts\register-sqlserver-connector.ps1
# rồi bật flag trong app:
#   MATERIAL_CDC_NORMALIZER_ENABLED=true
#   (tương ứng cho indexer)
```

Kiểm chứng: `test-infrastructure.ps1`, `run-cdc-probe.ps1`, `consume-cdc-events.ps1`,
`consume-normalizer-events.ps1`. Tài liệu nền: `infra/kafka/README.md`, `infra/kafka/VERIFICATION.md`.
