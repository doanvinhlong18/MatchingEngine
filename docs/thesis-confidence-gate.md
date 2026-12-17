# ConfidenceGate cho đồ án

Mã phục vụ đồ án được phát triển trên nhánh Git `do-an`. Các nhánh `prod` và
`dev` dành cho công việc công ty; không áp dụng thay đổi đồ án vào các nhánh đó.

## Chạy cấu hình đồ án

Sau khi cấp cấu hình hạ tầng và thư mục E5 local ONNX, bật Spring profile `do-an`
sau profile hạ tầng, ví dụ:

```text
--spring.profiles.active=dev,do-an
```

`application-do-an.yml` bật ADAPTIVE, E5 local ONNX và kiểm tra thuộc tính,
tắt GTE và online evaluation. Profile này dùng policy entropy đóng gói trong
classpath, không phụ thuộc thư mục làm việc. Chính sách đóng băng có `T=0.05`,
`H_max=0.74`, được hiệu chỉnh trên dev synthetic. Không hiệu chỉnh lại bằng
Test500/Hard240 và không coi policy này là calibration trên catalog công ty.
Có thể chỉ định policy khác bằng `MATERIAL_DO_AN_GATE_POLICY_FILE`.

## Định tuyến

Sau RRF và điều chỉnh thuộc tính, `ConfidenceGate` tính softmax trên năm điểm
đầu, rồi chuẩn hóa entropy bằng `log(5)`. Năm điểm gần nhau tạo entropy cao;
một điểm vượt trội tạo entropy thấp. Các trọng số softmax biểu thị sự tập trung
của điểm xếp hạng, không phải xác suất mã đúng.

Giữ baseline khi exact nguyên văn duy nhất được xác minh trong đúng phạm vi và
không có xung đột cứng. Với trường hợp không có exact, nhánh entropy chỉ giữ
baseline nếu truy hồi ngữ nghĩa khả dụng, đủ năm điểm hợp lệ, Top-1 lớn hơn
Top-2, không có xung đột cứng và `H <= 0.74`. Các trường hợp còn lại gọi mmBERT
khi đủ năm ứng viên. Danh sách thiếu năm ứng viên không được pad và không gọi
mô hình. Kiểm tra phản hồi, NONE, REVIEW và fallback giữ nguyên.

Java dùng concurrency 4, HTTP chunk 5, chờ cấp quyền 100 ms và ngân sách 10 s,
theo profile CPU đã nghiệm thu. Phía Python vẫn cần áp dụng cấu hình CPU đã
chọn trong `benchmark/profiles/mmbert-cpu-selected.env` và giới hạn container.

## Phạm vi số đo trong báo cáo

Các bảng và biểu đồ latency hiện có thuộc phép đo gọi mmBERT cho mọi query đủ
năm ứng viên, kể cả exact; harness đó không dùng ConfidenceGate. Giữ nguyên
protocol và số liệu lịch sử. Chưa có số đo latency mới cho cấu hình entropy,
vì vậy không gán các số đo cũ cho luồng có gate hoặc suy ra phần tăng tốc do gate.

Các sửa đổi latency và tối ưu CPU từ worktree `latency-chapter5` đã được sao chép
nguyên trạng sang worktree `do-an` để tập trung mã đồ án. Bản cũ và artifact đo
được giữ lại. Mô tả luồng và nguồn sơ đồ báo cáo nằm trong `docs/report/`.

## Tập hiệu chỉnh và phép đo riêng cho gate

`dev synthetic` của policy là 174 truy vấn: 166 truy vấn SELECT giữ mô tả hóa đơn
gốc, đối chiếu với tên vật tư được biến đổi có giữ nghĩa trong danh mục mô phỏng
875 mục, cộng 8 truy vấn NONE tự tạo. Đây là tập phát triển riêng để hiệu chỉnh định tuyến, không
phải dev 1.130 nhóm của mô hình. Nguồn đã đóng băng được xác minh bằng hash
trong policy. Không chọn lại T hoặc H trên Test500/Hard240.

Runner mới dùng `ConfidenceGateHarness`, gọi trực tiếp
`AdaptiveMaterialSearchService` và `ConfidenceGate` của cấu hình `do-an`. Tên
`mmbert` trong log runner này chỉ nhánh **có gate**, được khai báo rõ trong
`protocol.json`; các log all-five lịch sử vẫn giữ nguyên ý nghĩa.

```powershell
mvn.cmd -q -DskipTests test-compile dependency:build-classpath '-Dmdep.includeScope=test' '-Dmdep.outputFile=target/latency-classpath.txt'
python scripts/evaluate_confidence_gate.py run --output benchmark/reports/confidence-gate/<run-id-moi>
```

Đo gRPC local, batch 5, concurrency 1, ba lượt qua đủ 740 truy vấn; warm-up trên
dev 1.130 nhóm ít nhất 30 request và 30 giây, không tính vào kết quả. Báo tỷ lệ
gọi mô hình theo 740 truy vấn duy nhất; chất lượng cũng chỉ đếm một lần cho mỗi
query. Đối chiếu ID đích gốc trên 370 SELECT; NONE chỉ chấm khi tất cả ID mới
đều đã có nhãn âm trong nhóm gốc. Không công bố accuracy của toàn bộ 740 khi
chưa đủ nhãn. Không gọi model ở nhánh baseline; ở nhánh có gate, số hoàn tất
inference phải bằng số gate yêu cầu gọi. Lỗi hạ tầng/fallback làm lượt đo
không hợp lệ, không được trình bày như kết quả tăng tốc.

Lượt `gate-20261216-01` dừng tại kiểm tra tài nguyên trước khi khởi chạy Java:
RAM trống 0,55 GiB, commit trống 2,50 GiB sau khi Python báo sẵn sàng. Chưa có
mẫu latency hoặc kết quả chất lượng mới; không lấy số lịch sử điền thay.
