# Bổ sung nhận xét và hướng triển khai ở mục 5.5.3

Ở mức đồng thời 1, thông lượng giảm từ 41,82 xuống 5,02 truy vấn/giây khi bổ sung mmBERT. Nếu mọi dòng đều gọi mô hình, khối lượng 50 dòng tương đương khoảng 10 giây xử lý liên tục theo thông lượng này. Đây là ước lượng từ phép đo gRPC cục bộ, chưa phải độ trễ hóa đơn đã đo. Cấu hình CPU nên được dùng theo lô hoặc xử lý nền có hiển thị tiến độ; chưa có căn cứ cam kết thời gian phản hồi cho hóa đơn nhiều dòng.

Phương án thứ nhất là áp dụng ConfidenceGate ở mục 5.3.3: giữ gợi ý cơ sở cho trường hợp đủ tin cậy và chỉ gọi mmBERT cho ca khó có đủ năm ứng viên. Giao diện có thể hiển thị gợi ý cơ sở trước rồi cập nhật kết quả mô hình. Cần đo tỷ lệ dòng gọi mmBERT cùng độ chính xác và độ trễ của luồng có gate.

Phương án thứ hai là triển khai dịch vụ mmBERT trên GPU, kết hợp gom lô suy luận để tăng năng lực xử lý các dòng vẫn cần mô hình. Hai phương án có thể áp dụng đồng thời. GPU chưa được đo trong thử nghiệm này; độ trễ P50/P95, thông lượng và chi phí vận hành cần được kiểm chứng trên phần cứng và mức tải dự kiến.
