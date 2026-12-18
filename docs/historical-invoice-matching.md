# Đối chiếu hóa đơn với VTHH trong chứng từ bán hàng

Luồng dữ liệu:

```text
SAInvoiceDetail.SABillDetailID → SABillDetail.ID
                                     │
                       Description trên hóa đơn → query
                                     │
                     Catalog VTHH của cùng công ty → baseline Top-5
                                     │
             Đối chiếu với SAInvoiceDetail.MaterialGoodsID đã lưu
```

`SAInvoice` là chứng từ bán hàng, `SABill` là hóa đơn được liên kết trong cơ sở
dữ liệu này. Chỉ dùng khóa nối trực tiếp từng dòng. Không ghép bằng vị trí dòng,
tên gần giống hoặc chỉ số thứ tự. Không dùng tên VTHH trong danh mục làm query.

## Xuất dữ liệu

Chạy trong checkout `do-an`, dùng application UUID giống request gRPC:

```powershell
.\scripts\export-historical-invoice-matching.ps1 -SourceId eb99-gr1 -CompanyId 47806828-dd34-4a14-877c-f0e80b680294
```

Script chỉ thực hiện SELECT có tham số, đọc thông tin kết nối từ cấu hình hiện
có và kiểm tra source trùng database. Không ghi SQL, không reindex, không gọi
mmBERT và không in mật khẩu. Có thể chỉ định `-CreatedBefore` theo thời gian
local để giới hạn ngày tạo chứng từ. Thời gian kiểu SQL datetime được giữ
nguyên vì không chứa múi giờ. Hai truy vấn xuất được chạy tuần tự ở mức
read-committed, không phải ảnh sao lưu database tại một thời điểm nguyên tử.

Mỗi lần tạo thư mục mới dưới `benchmark/reports/historical-invoices-*`:

| Tệp | Nội dung |
| --- | --- |
| `source-snapshot.json`, `extraction.sql` | Dữ liệu gốc, SQL và thông tin thời điểm xuất |
| `dataset/historical-linked.csv` | Mọi cặp nối trực tiếp, giữ mã và mô tả của hai bên |
| `dataset/all-voucher-lines.csv`, `pairs.jsonl` | Cả dòng liên kết được và chưa liên kết được; JSONL giữ chi tiết truy vết |
| `dataset/main-reference.csv` | Các dòng đủ điều kiện đối chiếu chính |
| `dataset/review.csv` | Các dòng cần kiểm tra, kèm lý do |
| `dataset/queries.json` | Query hóa đơn đã gộp theo tên chuẩn hóa trong cùng source/công ty |
| `dataset/catalog.csv`, `catalog.json` | Toàn bộ danh mục công ty tại lúc xuất, kèm trạng thái hoạt động |
| `dataset/summary.json`, `manifest.json` | Số lượng, phạm vi và SHA-256 |

Mã SQL Server được đổi đúng thứ tự byte sang application UUID cho cả công ty,
VTHH và liên kết chứng từ; JSONL giữ cả hai dạng để truy vết. Chuẩn hóa tên chỉ
gồm Unicode NFC, không phân biệt hoa/thường và gộp khoảng trắng. Tên query gốc
được giữ nguyên khi đưa vào hệ thống, không thay bằng tên catalog.

## Quy tắc đối chiếu

Mã tham chiếu là lựa chọn đã lưu trong chứng từ; đây là **nhãn lịch sử UAT**,
chưa được thẩm định độc lập. Không tự coi mọi lựa chọn này là đúng về nghiệp vụ.
Mô tả hóa đơn/chứng từ và catalog có thể đã được sửa sau ngày lập.

Tập chính yêu cầu chứng từ đã ghi sổ, dòng có liên kết trực tiếp, mã thuộc danh
mục đang hoạt động của công ty và không có dấu hiệu bất nhất được phát hiện.
Dòng chưa ghi sổ, mã hóa đơn khác mã chứng từ, query có nhiều mã lịch sử, tên
thử nghiệm, tên trùng chính xác VTHH khác hoặc liên kết bị dùng lặp được đưa
vào bảng kiểm tra. Điều này không khẳng định các dòng ấy đều sai. Không lấy đa
số để sửa nhãn và không xóa chúng khỏi bản xuất đầy đủ.

Thiếu mã hoặc thiếu liên kết là chưa đủ căn cứ chấm, không phải NONE. Bộ này
chưa cung cấp nhãn âm để đo khả năng từ chối. Nên báo riêng tên trùng catalog
và tên khác catalog để thấy mức độ dễ/khó của dữ liệu. Không hiệu chỉnh H/T rồi
báo kết quả trên chính các query ấy; cần chia dev/test theo nhóm hóa đơn và
query, tránh tên lặp giữa hai tập, trước khi hiệu chỉnh.

## Chạy baseline thực và đối chiếu

Dùng harness có sẵn để truy hồi trên Elasticsearch local và E5 ONNX thật:

```powershell
mvn.cmd -q '-Dtest=BaselineCompanyReplayTest' '-Dbaseline.queries=<run>\dataset\queries.json' '-Dbaseline.output=<run>\live-baseline.json' test
python scripts/prepare_historical_invoice_matching.py score-baseline --dataset <run>\dataset --report <run>\live-baseline.json --output <run>\baseline-score
```

Harness không dùng mã tham chiếu làm đầu vào truy hồi. Nó chạy query tên hàng
trên catalog công ty, xuất Top-5 và quyết định gate trước inference; không gọi
mmBERT, không dùng SQL, không đo độ trễ toàn luồng. Mở rộng bí danh từ database
bị tắt trong harness, vì vậy đây là phép kiểm tra truy hồi chứ không phải phép
đo đầy đủ của ứng dụng.

Scorer kiểm tra checksum, ID/thứ tự ánh xạ query, ID ứng viên trùng và số lượng
catalog hoạt động. Số lượng catalog bằng nhau chưa chứng minh nội dung SQL/ES
giống hoàn toàn; cần kiểm tra snapshot chỉ mục nếu dùng kết quả làm benchmark
chính thức. Kết quả là mức đồng thuận Top-1/Top-5 với mã lịch sử, báo cả theo
query riêng biệt và trọng số số dòng. Truy hồi không thấy mã vẫn tính là không
khớp, không đổi nhãn thành NONE. Không gọi kết quả này là accuracy đã được
người dùng thẩm định hoặc chất lượng của nhánh mmBERT.

Trước khi đưa vào báo cáo, cần kiểm tra nhãn lịch sử và chạy lại đường gRPC
thật nếu muốn kết luận về ConfidenceGate, mmBERT hoặc latency.
