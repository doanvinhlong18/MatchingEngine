# Bộ hình mục 2.2 và Chương 5

Nguồn thiết kế là HTML chứa SVG, theo skill `diagram-design` 2.6.259 và profile
`mono-print` do người dùng chọn. Tám hình giữ nguyên nội dung kỹ thuật và số liệu
trong bản Google Docs đã đối chiếu. `data.json` chứa số đo được đọc từ bảng và
đoạn văn của báo cáo; `manifest.json` ghi phạm vi và nội dung được giữ lại.

Hai sơ đồ quy trình giữ đủ sáu bước, kiến trúc giữ chín thành phần, và sơ đồ
ConfidenceGate giữ các điều kiện định tuyến đang mô tả trong báo cáo. Các nhãn
được rút gọn; không thêm thành phần hoặc thay đổi quyết định của hệ thống.

Biểu đồ đặc trưng và latency dùng trục bắt đầu từ 0. Biểu đồ macro coverage giữ
miền 50–55% và ghi rõ miền này. Biểu đồ tải chỉ vẽ ba mức đồng thời đã đo; hai
đơn vị Query/s và P95 được đặt ở hai ô riêng. Số đo latency thuộc lượt gọi
mmBERT cho mọi query đủ năm ứng viên, không phải lượt đo có ConfidenceGate.

## Dựng lại

Chạy `build_figures.py` bằng Python 3.12 để tạo tám HTML từ bản DOCX nguồn đã
kiểm tra. Chạy các helper `self_check.py` và `verify_geometry.py` trong skill
cho từng HTML trước khi xuất. `render_figures.py preview` gọi bộ xuất PNG của
skill ở tỷ lệ 1, lưu ảnh kiểm tra trong `target/diagram-design-review/`.
`render_figures.py export` xuất PNG tỷ lệ 3 để chèn vào Google Docs.

Renderer dùng Playwright trong môi trường tác vụ và Chrome đã được máy chủ
cấp sẵn. Không tự tải trình duyệt. Font web trong HTML là Instrument Serif,
Geist và Geist Mono; PNG giữ nguyên hình thức hiển thị khi chèn vào báo cáo.
SVG được xuất bằng `scripts/export_svg.py` của skill từ HTML tương ứng.

Các nguồn và bộ hình trước được giữ nguyên; bộ này nằm trên nhánh `do-an`.
