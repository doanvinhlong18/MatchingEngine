# Kiểm tra baseline và hiệu chỉnh gate từ history

Lượt đo được lưu tại
`benchmark/reports/history-catalog-supplement-20261217145642`.
Mọi thay đổi mã nguồn trên nhánh `do-an`. Không đổi checkpoint mmBERT, API,
nhánh hoặc checkout công ty.

## Dữ liệu

History đóng băng có 123 query khác nhau của công ty
`47806828-dd34-4a14-877c-f0e80b680294`. Một dòng ghi chú thay thế hóa đơn bị
loại khỏi matching. Đã INSERT thêm 120 danh tính VTHH mô phỏng, hai query
khớp danh tính đã có. Đơn vị được lấy theo mô tả hóa đơn trong database thuế,
không lấy từ mã dự đoán. Bản catalog trước/sau và SQL đều được giữ trong lượt
đo. Catalog đang hoạt động có 1.429 mục, index mới
`material-goods-v1-20261217-history-150114`.

Tập mới hợp nhất các query có nhãn của bộ mô phỏng trước và 122 query hàng
hóa trong history. Gộp một query trùng và loại bốn NONE cũ có tên/model giờ
xuất hiện trong catalog mở rộng. Còn 1.743 query: 934 SELECT, 809 NONE.
Nhãn mới là danh tính được dựng có kiểm soát, không phải nhãn nghiệp vụ đã
được người dùng thẩm định. Không dùng bộ này để thay thế kết luận trên hóa
đơn thật, hoặc trình bày độ tăng do sửa catalog là cải tiến thuật toán.

Chia tập theo nhóm tên nguồn sau khi bỏ các số/model thành phần, giữ biến
thể cùng nhóm trong một tập bằng seed cố định: dev 480 (299 SELECT, 181 NONE),
test 1.263 (635 SELECT, 628 NONE). Quy tắc chia được khóa trước khi chạy đối
chứng. Đây chưa phải phép thử trên công ty mới hoặc tất cả họ sản phẩm chưa
từng xuất hiện.

## Baseline

Hai lượt chạy E5 ONNX + Elasticsearch thực, dùng cùng alias/catalog/query,
không gọi mmBERT và không dùng mở rộng bí danh SQL. Lượt trước tắt hai cờ
model-code/identity; lấy Top-1 trừ khi toàn Top-5 xung đột thuộc tính. Lượt sau
bật hai cờ: ưu tiên danh tính đủ token dù đảo thứ tự/viết tắt, phân biệt mã
model với hàm lượng/đóng gói, yêu cầu bằng chứng tên/model và không xung đột
cứng trước khi baseline độc lập chấp nhận mã. Thiếu bằng chứng thì abstain.

Các quy tắc chấp nhận baseline độc lập được gọi từ
`ProductIdentityEvidence.supportsBaselineSelection` trong harness. Không đồng
nhất nó với nhánh giữ baseline của ConfidenceGate: nhánh này còn xét tính
duy nhất, sự đồng thuận truy hồi và entropy. Đường ADAPTIVE thực tế tiếp tục
dùng mmBERT cho những ca được định tuyến; accuracy sau mmBERT chưa đo ở lượt
này. Cả hai lượt đối chứng dùng cùng bộ trích thuộc tính hiện hành, nên đây
là đối chứng bật/tắt kiểm tra định danh, không phải tái chạy nguyên binary cũ.

| Trên tập test | RRF + thuộc tính | Thêm kiểm tra định danh |
| --- | ---: | ---: |
| SELECT chọn đúng mã | 619/635 (97,48%) | 628/635 (98,90%) |
| NONE từ chối đúng | 28/628 (4,46%) | 567/628 (90,29%) |
| Đúng toàn bộ | 647/1.263 (51,23%) | 1.195/1.263 (94,62%) |

Sau cải thiện, Top-1 truy hồi đúng 634/635 và Top-5 chứa mã đích 635/635;
quy tắc chấp nhận giữ đúng 628 mã, từ chối sáu và chọn sai một mã. Không đổi
đáp án SELECT thành NONE khi truy hồi/ra quyết định sai. Điểm chính xác chung
phụ thuộc tỷ lệ NONE mô phỏng trong bộ này.

## T/H

Tập dev được quét T trong `{0.005,0.01,0.02,0.05,0.1,0.2,0.5,1.0}` và H
`0.00..0.99`, bước 0.01. Giữ cấu hình có ít nhất 30 ca nonexact được chấp
nhận, precision dev >=99%; tối đa số ca chấp nhận, rồi precision và T lớn hơn
khi hòa. Kiểm tra định danh/đồng thuận truy hồi giống gate Java, không dùng
nhãn test chọn ngưỡng.

Kết quả T=0.02, H=0.67, 50/50 nonexact dev đúng. Trên test, gate giữ 330 ca
với 308 ca đúng (93,33%), cần inference cho 904 ca (71,58%) và từ chối cứng
29 ca. Số định tuyến được replay qua ConfidenceGate Java trên toàn bộ 1.743
shortlist, không gọi mô hình. Không gọi tỷ lệ này là số cuộc HTTP đã đo hoặc
accuracy toàn luồng. Độ trễ và accuracy mmBERT mới chưa được đo.

Candidate policy nằm ở
`src/main/resources/config/adaptive/gate-entropy-history-synthetic.v2.json`.
Precision test chưa đạt 99%, nên không đổi mặc định T=0.05,H=0.74. Tính tương
thích lịch sử của mặc định không có nghĩa nó đã đạt 99% trên catalog mới.
Muốn thử candidate, đặt `MATERIAL_DO_AN_GATE_POLICY_FILE` đến classpath trên
trước khi khởi động lại Engine. Không tự mở rộng tìm kiếm bằng test để đạt
một kết quả đẹp hơn.

## Tái lập

```powershell
python -X utf8 scripts/evaluate_history_synthetic_baseline.py build --root <run> --old benchmark/reports/synthetic-company-applied-20261217144110
mvn.cmd -q '-Dtest=BaselineCompanyReplayTest' '-Dbaseline.identityGuards=false' '-Dbaseline.queries=<run>\benchmark-queries.json' '-Dbaseline.output=<run-moi>\baseline-before-all.json' test
mvn.cmd -q '-Dtest=BaselineCompanyReplayTest' '-Dbaseline.identityGuards=true' '-Dbaseline.queries=<run>\benchmark-queries.json' '-Dbaseline.output=<run-moi>\baseline-after-all.json' test
python -X utf8 scripts/evaluate_history_synthetic_baseline.py summarize --root <run> --before <run-moi>\baseline-before-all.json --after <run-moi>\baseline-after-all.json
```

Giữ các đầu vào/split đóng băng và dùng output mới. Code cải tiến và profile
mới cần restart Engine trong IDE để tiến trình đang chạy nhận cấu hình;
lượt đo không dừng hoặc khởi động lại tiến trình IDE của người dùng.

Đã cập nhật Google Docs ở 5.6.1/Bảng 5.7, thêm dẫn chiếu ở 5.3.3. Phần 5.5
giữ số liệu latency lịch sử cùng T/H cũ, không gán cho phép đo mới.
