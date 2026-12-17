## 5.6 Đánh giá hiệu quả đối sánh toàn luồng

Phép đo đối chiếu mã gợi ý trong phản hồi gRPC của hai luồng với nhãn của cùng 740 truy vấn ở mục 5.5. Mỗi truy vấn chỉ được chấm một lần. Cấu hình gọi mmBERT cho mọi truy vấn đủ năm ứng viên, tắt ConfidenceGate; vì vậy, kết quả này chưa đánh giá chế độ định tuyến ở mục 5.3.3.

Với nhóm SELECT, chỉ chọn đúng mã đích gốc mới được tính đúng; trả NONE hoặc truy hồi bỏ sót mã đích đều tính sai. Nhóm NONE chỉ được chấm khi toàn bộ Top-5 thực tế đã có nhãn âm trong nhóm gốc. Theo điều kiện này, 399/740 truy vấn đủ nhãn để chấm, gồm 370 SELECT và 29 NONE; 341 truy vấn NONE còn lại chưa tham gia tỷ lệ đúng.

*Bảng 5.6. Độ chính xác toàn luồng trên phần đủ nhãn của 740 truy vấn*

| Phạm vi chấm | Baseline: đúng/tổng (%) | Baseline + mmBERT: đúng/tổng (%) |
| --- | --- | --- |
| Test500 – SELECT | 247/250 (98,80%) | 245/250 (98,00%) |
| Hard240 – SELECT | 39/120 (32,50%) | 41/120 (34,17%) |
| Test500 – NONE đủ nhãn | 0/29 (0,00%) | 29/29 (100,00%) |
| Tổng phần đủ nhãn | 286/399 (71,68%) | 315/399 (78,95%) |

Trên 370 truy vấn SELECT, hai luồng cùng chọn đúng 286 mã (77,30%); mmBERT sửa năm lỗi nhưng cũng làm sai năm kết quả đúng. Số chọn sai mã giảm từ 84 còn 11, đồng thời có 73 truy vấn được trả NONE. Trên 29 NONE đủ nhãn, mô hình từ chối đúng toàn bộ, đưa tỷ lệ đúng của phần 399 truy vấn tăng 7,27 đpt. Lợi ích quan sát được là hạn chế ghép nhầm; chưa thấy gia tăng số đúng mã trên SELECT.

Phép đo dùng danh mục tái dựng, Test500 có nhãn LLM và Hard240 là dữ liệu tổng hợp. Chưa đủ căn cứ công bố độ chính xác trên toàn bộ 740 truy vấn hoặc suy rộng kết quả sang dữ liệu vận hành thực tế.
