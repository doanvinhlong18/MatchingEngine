### 5.6.1 Cải thiện baseline và hiệu chỉnh ConfidenceGate trên dữ liệu mô phỏng

Phép kiểm tra bổ sung sử dụng danh mục 1.429 VTHH của một công ty, gồm 1.309 mục gốc (916 mục được biến đổi cách viết) và 120 mục dựng thêm từ lịch sử đối sánh. Bộ dữ liệu có 1.743 truy vấn với 934 nhãn SELECT và 809 nhãn NONE mô phỏng; 480 truy vấn dùng cho hiệu chỉnh và 1.263 truy vấn dùng để kiểm tra. Các biến thể cùng nhóm tên sản phẩm được giữ trong một tập. Đây là phép thử có kiểm soát, chưa phải nhãn nghiệp vụ được thẩm định độc lập.

Baseline được bổ sung kiểm tra định danh: ưu tiên tên giữ đủ thành phần dù thay đổi thứ tự hoặc viết tắt, phân biệt mã model với hàm lượng và quy cách, đồng thời từ chối chọn khi tên/model không đủ bằng chứng hoặc có xung đột cứng. Hai cấu hình đối chứng dùng cùng catalog và query, chạy BM25, E5 ONNX, RRF và bộ kiểm tra thuộc tính hiện hành; không gọi mmBERT hay mở rộng bí danh từ SQL.

Bảng 5.7. Kết quả baseline trên tập kiểm tra có nhãn mô phỏng

| Chỉ tiêu | RRF + thuộc tính | Bổ sung kiểm tra định danh |
| SELECT: chọn đúng mã | 619/635 (97,48%) | 628/635 (98,90%) |
| NONE: từ chối đúng | 28/628 (4,46%) | 567/628 (90,29%) |
| Accuracy chung | 647/1263 (51,23%) | 1195/1263 (94,62%) |

Nhóm SELECT có mã đích trong Top-5 ở cả 635 trường hợp. Tuy vậy, baseline chỉ chấp nhận đúng 628 mã: sáu trường hợp bị từ chối và một trường hợp chọn sai mã. Kết quả cho thấy cần tách chất lượng truy hồi khỏi quyết định chấp nhận kết quả.

Nhiệt độ T được quét trên tám giá trị từ 0,005 đến 1,0; ngưỡng entropy chuẩn hóa H được quét từ 0,00 đến 0,99, bước 0,01. Chỉ xét cấu hình có ít nhất 30 ca không khớp nguyên văn được giữ ở baseline và precision trên dev đạt từ 99%, sau đó chọn cấu hình giữ được nhiều ca nhất. Kết quả chọn T = 0,02 và H = 0,67, với 50/50 ca đúng trên dev.

Khi khóa hai tham số này và áp dụng lên tập kiểm tra, gate giữ 330/1.263 truy vấn ở baseline, trong đó 308 ca đúng (precision 93,33%); 904 truy vấn (71,58%) cần chuyển sang mmBERT, còn 29 ca bị từ chối do xung đột thuộc tính. Precision chưa đạt mục tiêu 99%, nên policy mới được lưu để thử nghiệm, chưa thay cấu hình mặc định. Lượt này chưa đo accuracy sau mmBERT hoặc độ trễ mới; các số liệu ở mục 5.5 vẫn thuộc cấu hình T = 0,05 và H = 0,74.