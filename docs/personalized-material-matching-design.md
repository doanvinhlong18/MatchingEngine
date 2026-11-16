# Thiết kế matching theo thói quen người dùng trong một công ty

Trạng thái: đề xuất, chưa triển khai. Phạm vi: BE (200133ebwebbe) -> dbtservice -> MaterialGoodsMatchingEngine; giữ nguyên contract trả về Top-1 + Top-K và không tự động chấp nhận gợi ý.

## 1. Bối cảnh và nguyên tắc

- BE lưu quan hệ nhiều-nhiều user–org tại `EbUserOrganizationUnit(UserId, OrgId)`; một user có thể tham gia nhiều org, một org có thể có nhiều user. Org đang làm việc được lấy từ security principal, không suy ra từ user ID.
- Catalog vật tư và truy vấn search được giới hạn bởi `sourceId + companyId`. Memory phải có cùng phạm vi; cùng user hoặc cùng tên vật tư ở công ty khác không được dùng chéo.
- Thói quen là tín hiệu *xếp hạng*, không phải bằng chứng vật tư đúng. Exact code/name và hard attribute conflict giữ nguyên ưu tiên/ràng buộc; catalog inactive không được đề xuất.
- Một mô tả có thể xuất hiện nhiều dòng trong hóa đơn. `MatchResponse` đang là map theo raw description nên các dòng trùng nhận cùng gợi ý; feedback vẫn cần `invoiceId + externalItemId` để ghi lựa chọn cuối của từng dòng.

## 2. Luồng nghiệp vụ

```text
User đăng nhập, chọn org ở BE
  -> BE xác thực quyền user–org, lấy companyId/orgId từ security context
  -> BE gửi companyId, userId ổn định, descriptions qua dbtservice
  -> dbtservice truyền nguyên context và routing-key sang Match
  -> engine tìm ứng viên hybrid/legacy, kiểm tra hard constraints, rerank
  -> đọc memory đúng sourceId + companyId + userId + queryKey
  -> cộng boost có giới hạn cho ứng viên hợp lệ, sắp xếp lại Top-1/Top-K
  -> dbtservice/BE/FE giữ nguyên thứ tự; user xác nhận hoặc đổi vật tư
  -> BE gửi SubmitFeedback theo từng item (idempotency key)
  -> engine lưu event, cập nhật memory bất đồng bộ; lần Match tiếp theo mới thấy tín hiệu
```

Đường ghi feedback phải độc lập với khả năng đọc memory: lỗi/cold cache memory không được làm lỗi Match; lỗi cập nhật aggregate không được làm mất event đã lưu. Không ghi thói quen từ việc chỉ *hiển thị* gợi ý.

## 3. Định danh, phân quyền, hợp đồng

| Trường | Nguồn chuẩn | Quy tắc |
| --- | --- | --- |
| `sourceId` | routing-key được resolve tại engine | Luôn có trong key memory vì các nhóm DB có thể trùng UUID. |
| `companyId` | org được chọn và xác thực ở BE | Bắt buộc khi đọc/ghi memory; không dùng company do client tự khai báo mà không kiểm tra. |
| `userId` | ID user nội bộ ổn định của BE | Chuẩn hóa string từ `EbUser.Id`; không dùng login/email hoặc chuỗi ghép login–org. |
| `queryKey` | `QueryProcessor` tại engine | Dùng phiên bản normalizer + lexical key; raw input chỉ để audit, không làm key. |
| `materialGoodsId` | catalog của đúng source/company | Kiểm tra active, company và thuộc tính trước khi boost. |
| `invoiceId + externalItemId` | BE | Phân biệt feedback của hai dòng có cùng description. |

Cần xác minh luồng BE thực tế truyền *ID ổn định* chứ không phải login ở cả Match và SubmitFeedback. Hiện proto có `user_id`, dbtservice truyền tiếp, nhưng không có kiểm tra membership trong engine. Giao tiếp nội bộ phải được xác thực; BE là nơi xác thực user–org. Engine chỉ tin context từ caller nội bộ đáng tin và phải reject/disable personalization nếu companyId không hợp lệ. Nếu userId thiếu, chỉ dùng memory cấp công ty; không gộp vào một user rỗng.

Feedback proto hiện chưa chứa partner tax code, normalized input, điểm các tầng; entity History có các cột đó nhưng `submitFeedback` chưa set. MVP không dựa vào các cột chưa được điền. Nếu muốn học theo nhà cung cấp, phải bổ sung context và kiểm chứng nguồn dữ liệu ở BE trước.

## 4. Dữ liệu và cập nhật

Giữ `MaterialGoodsMappingHistory` làm event gốc (append-only). Bổ sung migration cho `MaterialGoodsMappingMemory`/aggregate hoặc bảng mới với key tối thiểu `(sourceId, companyId, scope, userIdOrNull, queryKeyVersion, queryKey, materialGoodsId)`, `weightedPositive`, `weightedNegative`, `lastSelectedAt`, `lastCorrectedAt`, `eventCount`, `updatedAt`, và unique index tương ứng. Tránh nullable userId trong unique key SQL bằng scope + user key sentinel nội bộ tách biệt.

- Một event chọn cuối cùng là positive cho mã được chọn. Nếu user đổi khỏi Top-1 đã hiển thị, ghi negative cho Top-1 cũ; chọn mã ngoài danh sách vẫn là positive nhưng `selectedRank=null`.
- Không coi `wasTop1=true` là xác nhận chắc chắn. Chỉ tăng trọng số yếu khi BE xác nhận người dùng đã lưu/chấp nhận; event hiển thị hoặc auto-fill không phải nhãn dương.
- Dedupe theo `feedbackEventId` ổn định (invoice, item, save revision), hoặc unique key sự kiện tương đương; retry gRPC không được cộng đếm hai lần. Khi người dùng sửa lựa chọn của cùng item, ghi revision mới và bù/loại hiệu lực event trước (không cộng dồn cả hai như hai sở thích độc lập).
- Backfill chỉ lịch sử có `companyId`, vật tư còn hợp lệ và nguồn event rõ ràng; các hàng cũ không có sourceId/userId hoặc `wasAutoMatched` không đáng tin phải loại hoặc gán trọng số thấp sau audit.
- Đọc batch theo toàn bộ queryKey của request, không N+1 SQL trên từng dòng; cache ngắn theo source/company/scope/queryKey, invalidate hoặc TTL sau feedback. Khi memory DB lỗi, score boost bằng 0.

## 5. Thuật toán MVP

1. Lấy ứng viên hybrid/legacy và hoàn tất validation/rerank như hiện tại. Lọc hard conflict trước khi dùng memory.
2. Với mỗi query, lấy thống kê cá nhân `(source, company, user, query)` và công ty `(source, company, query)`. Công ty có nhiều tài khoản nên một user không được áp đảo bằng việc ghi nhiều event: giới hạn contribution theo user/item/thời gian hoặc tính số user độc lập.
3. Tính evidence giảm dần theo tuổi event (ví dụ half-life 90 ngày, chỉ là tham số thử nghiệm), trọng số correction > explicit confirmation > passive acceptance. Áp dụng smoothing và minimum support; user ít dữ liệu lùi về công ty, công ty ít dữ liệu lùi về baseline.
4. `finalScore = baseScore + boundedHabitBoost`, trong đó boost cá nhân và công ty có trần riêng, có thể cấu hình và log lý do. Không vượt hard conflict, không hạ exact match chắc chắn bằng tín hiệu thói quen yếu. Giai đoạn đầu chỉ đổi thứ tự ứng viên đã có trong Top-K.
5. Trường hợp mã thường chọn không nằm trong Top-K: mở rộng retrieval riêng theo materialGoodsId đúng company, kiểm tra active/attribute và giới hạn số candidate được thêm. Bật sau MVP, không tự ý lấy từ toàn catalog theo user history.

Ví dụ: user A của công ty C nhiều lần sửa `bút bi xanh` thành X, user B thường chọn Y. A ưu tiên X, B ưu tiên Y; user mới nhận ưu tiên công ty nếu có đồng thuận đủ mạnh. Với công ty D, lịch sử C không tồn tại trong truy vấn.

## 6. Đánh giá và rollout

- Baseline trên cùng dữ liệu: hybrid hiện tại, company-only, user+company. Split *toàn cục theo thời gian*: tại thời điểm feedback t chỉ dùng event trước t, tránh leakage. So sánh theo công ty lớn/nhỏ, user mới/cũ, query phổ biến/hiếm.
- Metrics: selected-item@1/@5, MRR@5, tỷ lệ sửa Top-1, tỷ lệ hard conflict, số user độc lập hỗ trợ boost, memory hit rate, fallback, p95 batch latency, coverage userId và feedback dedupe/correction.
- Offline replay chưa đủ chứng minh cải thiện vì nhãn chịu ảnh hưởng bởi thứ tự gợi ý cũ. Shadow log `baselineTop1` và `personalizedTop1` (không đổi response), sau đó A/B theo company hoặc user ổn định; giới hạn tỷ lệ bật, kill switch và rollback tức thời. Không bật auto-match từ habit trong MVP.
- Bảo mật: không ghi raw text/userId vào log metrics có cardinality cao; truy vấn aggregate luôn lọc source/company; retention và xóa lịch sử khi user/org bị xóa phải theo chính sách dữ liệu của BE.

## 7. Kế hoạch triển khai

1. **Contract/audit**: trace BE -> dbtservice cho userId, companyId, itemId, feedback khi lưu/sửa; kiểm tra membership và coverage thực tế. Chốt idempotency/correction semantics.
2. **Event và migration**: bổ sung sourceId, normalizedInput/version và dedupe key vào History hoặc event riêng; backfill có kiểm soát, index theo source/company/query/time; cập nhật aggregate idempotent.
3. **Reader/ranker shadow**: đọc memory theo batch, feature flag độc lập; log baseline vs boosted và lý do, không đổi thứ tự trả về.
4. **Rollout**: replay theo thời gian, A/B giới hạn, tăng dần nếu chất lượng và isolation đạt gate; hỗ trợ tắt riêng user boost hoặc company boost.

## 8. Test bắt buộc

- Hai user cùng company chọn khác nhau; user mới dùng fallback company; cùng user ở hai company không rò lịch sử; cùng companyId ở hai source không rò.
- Feedback retry không nhân đôi; sửa lựa chọn không giữ positive cũ; nhiều item cùng raw description nhưng khác itemId được ghi riêng.
- Vật tư inactive/hard conflict không được boost; exact mạnh không regression; memory timeout/error giữ nguyên baseline; thiếu userId không trộn các user.
- Batch nhiều query không N+1, shadow không đổi response, flag off cho kết quả giống baseline.

## Tham chiếu mã hiện tại

- BE: `EbUserOrganizationUnitRepository`, `DomainUserDetailsService` (quan hệ user–org và lựa chọn org).
- dbtservice: `MaterialGoodsLookupGrpcServiceImpl`, `MaterialGoodsMatchingGrpcClientImpl`.
- Engine: `material_matching.proto`, `MaterialMatchingGrpcServiceImpl`, `MaterialGoodsMappingHistory`, `HybridMaterialSearchService`.
