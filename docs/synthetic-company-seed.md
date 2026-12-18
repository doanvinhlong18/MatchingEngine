# Catalog và query mô phỏng cho công ty test

Tạo một catalog riêng từ ảnh chụp lịch sử, đổi khoảng 70% tên và mã quản lý
nội bộ. Các biến thể tên giữ nguyên mọi token có số: model, hàm lượng, kích cỡ
và quy cách. Chỉ thay cách viết tắt, dấu hoặc thứ tự mô tả. 30% còn lại giữ
tên/mã nguồn. Khi áp dụng bằng UPDATE, giữ ID VTHH thực tế của công ty test.
ID trong seed chỉ dùng để thiết kế bộ thử, được ánh xạ lại trước khi chấm.

SELECT giữ tên hóa đơn từ các cặp trùng tên catalog nguồn. Không dùng các cặp
lịch sử khác tên chưa được thẩm định; các tên có nhiều ID trùng nhau sau chuẩn
hóa cũng không được gán một mã đúng duy nhất.

NONE là query mô phỏng có tên gần sản phẩm trong catalog nhưng khác một chữ
số trong model. Model mới phải vắng trong cả tên nguồn và tên biến thể, kể cả
khi bỏ dấu và ký tự phân cách. Không đổi mã quản lý rồi coi đó là sản phẩm
khác. Chỉ chọn nhóm có model rõ, không dùng hàm lượng thuốc, số lượng đóng gói,
biển số hoặc mã kho vận chuyển làm model. Những tên chứa nhiều model có thể là
bí danh của nhau được bỏ qua khi sinh NONE.

Đây là quy tắc dựng danh tính sản phẩm giả định, chưa phải nhãn được thẩm định
độc lập. Xem `no-match-review.csv` để kiểm tra các model và tên thiếu thông tin
trước khi dùng cho accuracy. Các query NONE tập trung ở các nhóm có model rõ;
không suy ra tỷ lệ NONE hoặc chất lượng matching thực tế từ bộ cân bằng này.

## Tạo lại

```powershell
python -X utf8 scripts/build_synthetic_company_seed.py build --historical-dataset benchmark/reports/historical-invoices-20261217140732/dataset --output <thu-muc-moi>
```

Script ghi file, không kết nối database. Nó kiểm tra checksum nguồn, dùng seed
cố định, giữ số SELECT/NONE bằng nhau và không ghi đè artifact cũ. Manifest ghi
checksum các file; `summary.json` không chứa số đo accuracy hay latency giả.

## Cập nhật catalog đang có

Từ seed đã đóng băng, tạo SQL UPDATE và rollback trong một thư mục mới:

```powershell
python -X utf8 scripts/prepare_synthetic_catalog_update.py --seed-dataset benchmark/reports/synthetic-company-seed-20261217142400 --output <thu-muc-update-moi>
```

Mở `update-test-company.sql`, thay NULL ở `@TargetCompanyIdApplication` bằng
CompanyID ứng dụng của công ty test riêng đã có catalog tương ứng. Chạy toàn
bộ file trong database test ghi ở đầu script. Không dùng file INSERT cũ cho
luồng cập nhật này. Trình sinh SQL không kết nối hoặc sửa database.

Script ưu tiên ID seed/source đã biết. Nếu ID khác, cặp tên/mã nguồn hoặc
tên/mã biến thể phải khớp chính xác và không mơ hồ. Thiếu mục hoặc ánh xạ mơ
hồ thì dừng trước khi sửa catalog; UPDATE không thể tự tạo mục còn thiếu.
Giữ nguyên ID, đơn vị và các liên kết chứng từ. Chỉ cập nhật tên/mã khi có
khác biệt. Các VTHH dư ngoài bộ thử của cùng công ty được đặt `IsActive=0` để
không còn bản tên gốc lọt vào truy hồi; không xóa ID hay chứng từ.

Khi người dùng chỉ định cập nhật trực tiếp công ty nguồn, dùng tùy chọn
`--target-company-id <APPLICATION-UUID>` để gắn cố định lượt SQL với đúng công
ty đó. SQL mặc định vẫn chặn công ty nguồn nếu không có chỉ định này. Lượt
đã áp dụng ngày 17/12/2026 nằm tại
`benchmark/reports/synthetic-company-applied-20261217144110/APPLIED.md`:
916 VTHH đổi tên/mã, 393 giữ nguyên, ID và các dòng chứng từ được bảo toàn.
Sau cập nhật, catalog của công ty này là biến thể mô phỏng; ảnh chụp trước
cập nhật vẫn được giữ riêng cho đối chiếu dữ liệu lịch sử.

Toàn bộ thay đổi nằm trong transaction. Bản trước và sau lưu tại
`thesis_benchmark.MatchingCatalogUpdateBackup`; nhãn tại
`MatchingCatalogUpdateQuery` dùng ID thực tế đã ánh xạ. Chạy lại cùng lượt
kiểm tra trạng thái, không áp dụng lại mù quáng. File `rollback-test-company.sql`
khôi phục tên/mã/trạng thái trước đó; nếu những trường này bị sửa thêm sau
lượt cập nhật, rollback dừng để tránh ghi đè. Sau rollback, dùng `--run-tag`
mới nếu cần tạo lượt cập nhật tiếp, giữ lịch sử các lượt cũ.

Reindex vào index mới, riêng cho lần thử, để không trộn với snapshot cũ:

```powershell
.\infra\elasticsearch\scripts\run-full-reindex.ps1 -Profile do-an -SourceId eb99-gr1 -CompanyId <APPLICATION-UUID> -PhysicalIndex <ten-index-thu-moi> -Execute
```

Lệnh reindex hiện có chuyển read alias sang index thử. Đây là bước người dùng
chạy sau UPDATE hoặc rollback; sửa SQL không tự loại tài liệu cũ trong ES.
Cần index mới chứa đúng catalog hiện hành, tránh giữ bản tên cũ trong chỉ mục.

Lưu bảng ID-map cuối script thành CSV có tiêu đề. Tạo JSON query cho harness
với cùng CompanyID và ID-map từ lượt UPDATE:

```powershell
python -X utf8 scripts/build_synthetic_company_seed.py materialize --dataset <thu-muc-update> --company-id <APPLICATION-UUID> --id-map <material-id-map.csv> --output <tep-query-moi.json>
```

Trình tạo query kiểm tra CompanyID, run ID, ánh xạ đủ catalog và ID trùng;
không dùng ID seed làm đáp án nếu catalog giữ các ID khác.

Giữ tất cả biến thể cùng `group_id` trong một tập và rà thêm nhóm model/bí danh
tương đương trước khi chia dev/test. Công bố riêng với dữ liệu hóa đơn lịch sử;
không thay các kết quả trên dữ liệu thật bằng kết quả của bộ mô phỏng.
