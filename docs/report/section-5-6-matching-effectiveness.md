## 5.6 Đánh giá hiệu quả đối sánh toàn luồng

### 5.6.1 Phạm vi và quy tắc chấm

Phép đo đối chiếu mã gợi ý trong phản hồi gRPC của hai luồng với nhãn của cùng 740 truy vấn. Mỗi truy vấn chỉ được chấm một lần. Lượt đo gửi mmBERT cho mọi truy vấn đủ năm ứng viên và tắt ConfidenceGate; vì vậy, đây là phép so sánh tác động của bước chọn mmBERT, chưa phải phép đo routing theo entropy.

Với nhóm SELECT, chỉ chọn đúng mã đích gốc mới được tính đúng; trả NONE hoặc truy hồi bỏ sót mã đích đều tính sai. Nhóm NONE chỉ được chấm khi toàn bộ Top-5 thực tế đã có nhãn âm trong nhóm gốc. Theo điều kiện này, 399/740 truy vấn đủ nhãn để chấm, gồm 370 SELECT và 29 NONE; 341 truy vấn NONE còn lại chưa tham gia tỷ lệ đúng.

### 5.6.2 So sánh baseline và baseline + mmBERT

Hai nhánh nhận cùng 740 truy vấn và cùng danh sách năm ứng viên do baseline truy hồi. Nhánh baseline giữ quyết định của luồng cơ sở; nhánh baseline + mmBERT gửi danh sách này cho mô hình chọn mã hoặc NONE. Độ chính xác chỉ tính trên 399 truy vấn đủ nhãn: baseline đạt 286/399 = 71,68%, còn baseline + mmBERT đạt 315/399 = 78,95%.

*Bảng 5.7. Độ chính xác toàn luồng trên phần đủ nhãn của 740 truy vấn*

| Phạm vi chấm | Baseline: đúng/tổng (%) | Baseline + mmBERT: đúng/tổng (%) |
| --- | --- | --- |
| Test500 – SELECT | 247/250 (98,80%) | 245/250 (98,00%) |
| Hard240 – SELECT | 39/120 (32,50%) | 41/120 (34,17%) |
| Test500 – NONE đủ nhãn | 0/29 (0,00%) | 29/29 (100,00%) |
| Tổng phần đủ nhãn | 286/399 (71,68%) | 315/399 (78,95%) |

### 5.6.3 Diễn giải kết quả và giới hạn

Trên 370 truy vấn SELECT, hai luồng cùng chọn đúng 286 mã (77,30%); mmBERT sửa năm lỗi nhưng cũng làm sai năm kết quả đúng. Số chọn sai mã giảm từ 84 còn 11, đồng thời có 73 truy vấn được trả NONE. Trên 29 NONE đủ nhãn, mô hình từ chối đúng toàn bộ, đưa tỷ lệ đúng của phần 399 truy vấn tăng 7,27 đpt. Lợi ích quan sát được là hạn chế ghép nhầm; chưa thấy gia tăng số đúng mã trên SELECT.

Phép đo dùng danh mục tái dựng, Test500 có nhãn LLM và Hard240 là dữ liệu tổng hợp. Chưa đủ căn cứ công bố độ chính xác trên toàn bộ 740 truy vấn hoặc suy rộng kết quả sang dữ liệu vận hành thực tế.
