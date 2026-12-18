## 5.5 Đánh giá hiệu năng hệ thống

### 5.5.1 Môi trường và phương pháp đo

Phép đo được thực hiện trên Engine đang chạy local với hồ sơ do-an và ConfidenceGate. Độ trễ tính từ lúc chương trình khách gửi yêu cầu gRPC đến khi nhận đủ phản hồi, bao gồm truy hồi, định tuyến và suy luận mmBERT khi được gọi. Giao diện, dịch vụ nghiệp vụ và đồng bộ hóa đơn thuế nằm ngoài phạm vi đo.

Bảng 5.3. Môi trường và cấu hình đo trên hệ thống local

| Thành phần | Thiết lập |
| --- | --- |
| Máy đo | Intel Core i5-10400, 6 nhân/12 luồng; RAM 32 GiB; Windows, Docker Desktop |
| Dữ liệu | 120 mô tả khác nhau từ lịch sử đối sánh; danh mục 1.309 vật tư của một công ty |
| Truy hồi | BM25 + E5 local ONNX + RRF + kiểm tra thuộc tính |
| mmBERT | mmbert-joint-full-epoch3, FP32; 6 CPU, RAM 4 GiB; 6 luồng, lô suy luận 2 |
| ConfidenceGate | Nhiệt độ T = 0,05; ngưỡng entropy chuẩn hóa H = 0,74 |

Java gom tối đa năm truy vấn trong mỗi yêu cầu HTTP, giới hạn bốn lượt gọi mmBERT đồng thời và chờ cấp quyền tối đa 100 ms. Python dùng một worker suy luận và hàng đợi tám yêu cầu để kiểm soát bộ nhớ và số lượt thực thi đồng thời. Engine chờ mmBERT tối đa 30 giây; Python giới hạn 10 giây cho mỗi yêu cầu HTTP; thời hạn gRPC là 30 giây.

Trước khi đo, hệ thống được làm nóng tối thiểu 30 yêu cầu và 30 giây, thêm năm yêu cầu trước mỗi ô; các mẫu này bị loại khỏi thống kê. Phép đo sau làm nóng chạy ba lượt qua 120 mô tả với lô 1, 5 và 20 truy vấn/yêu cầu ở mức đồng thời 1. Phép đo tải dùng lô 5 ở mức đồng thời 1, 2 và 4, phát tải 180 giây mỗi ô, không thử lại hoặc dùng bộ nhớ đệm dự đoán. Thông lượng tính theo thời gian thực, gồm thời gian chờ các yêu cầu đang chạy kết thúc.

### 5.5.2 Độ trễ và tỷ lệ gọi mmBERT

Sau truy hồi, ConfidenceGate giữ kết quả baseline cho truy vấn đủ tin cậy; ca chưa đủ tin cậy được chuyển sang mmBERT khi có đủ năm ứng viên. Mỗi lượt qua 120 mô tả có 75 truy vấn (62,50%) giữ kết quả baseline và 45 truy vấn (37,50%) gọi mmBERT. Cả 45 ca suy luận đều hoàn tất và trả NONE; NONE là quyết định hợp lệ của mô hình, không phải lỗi dịch vụ.

Bảng 5.4. Độ trễ toàn luồng sau làm nóng, có ConfidenceGate

| Truy vấn/yêu cầu | Số yêu cầu | P50 (ms) | P95 (ms) |
| --- | --- | --- | --- |
| 1 | 360 | 92,9 | 368,5 |
| 5 | 72 | 582,9 | 923,1 |
| 20 | 18 | 2.454,5 | 4.496,2 |

P50 và P95 được tính từ các yêu cầu gộp của ba lượt, bao gồm cả nhánh giữ baseline và nhánh gọi mmBERT. Đây là độ trễ toàn luồng có định tuyến, không phải phép so sánh hai cấu hình chạy riêng. Lô 20 chỉ có 18 mẫu nên P95 mang tính khảo sát.

### 5.5.3 Khả năng phục vụ, giới hạn và hướng hoàn thiện

Bảng 5.5. Kết quả phát tải local có ConfidenceGate (5 truy vấn/yêu cầu)

| Đồng thời | Hoàn tất/tổng yêu cầu | P50 (ms) | P95 (ms) | Truy vấn/s | Gọi mmBERT (%) |
| --- | --- | --- | --- | --- | --- |
| 1 | 288/288 | 608,3 | 1.055,5 | 7,99 | 37,50 |
| 2 | 355/355 | 915,7 | 1.955,6 | 9,82 | 37,69 |
| 4 | 344/344 | 1.957,6 | 4.118,0 | 9,48 | 37,33 |

Ba ô tải hoàn tất 987/987 yêu cầu, không có lỗi gRPC, quá thời gian chờ hoặc chuyển sang luồng dự phòng; mọi truy vấn được chuyển sang mmBERT đều hoàn tất suy luận. Tỷ lệ gọi mô hình tính trên số truy vấn và dao động nhẹ do phát tải lặp, dừng theo thời gian. Số hoàn tất được đối chiếu theo từng ô giữa log chương trình khách và log quyết định của Engine.

Mức đồng thời 2 đạt 9,82 truy vấn/s; tăng lên 4 không cải thiện thông lượng, trong khi P95 tăng từ 1.955,6 lên 4.118,0 ms. Ở mức 4, P50 chờ tại Python là 1.098,0 ms và P50 suy luận là 518,4 ms, tính theo từng nhóm HTTP. Các phân vị thành phần được thống kê riêng, không cộng để suy ra độ trễ toàn luồng.

Với hóa đơn nhiều dòng, hệ thống cần xử lý theo lô hoặc chạy nền có hiển thị tiến độ. ConfidenceGate giới hạn số ca gọi mô hình; hướng mở rộng là dùng GPU kết hợp gom lô cho các ca còn lại. GPU và độ trễ xử lý trọn một hóa đơn chưa được đo. Kết quả chỉ phản ánh gRPC local trên danh mục của một công ty và tập 120 mô tả, chưa đại diện cho production hoặc chất lượng đối sánh.
