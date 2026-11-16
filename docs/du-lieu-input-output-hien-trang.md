# Schema dữ liệu cho Material Goods Matching Engine

> Đối chiếu code ngày 14/10/2026. Schema mock ở mục 1–6 là đề xuất dữ liệu; contract gRPC hiện hành ở mục 7. Xem [hiện trạng và evidence](README.md).

> Mục tiêu: nếu không còn truy cập database thật, nhóm vẫn có thể tự mock catalog và generate dữ liệu test đúng cấu trúc.

## 1. Bộ dữ liệu tối thiểu

```text
mock-data/
|-- catalog.json
|-- aliases.json
|-- queries-train.json
|-- queries-dev.json
|-- queries-test.json
`-- feedback.json       # không bắt buộc
```

Quan hệ dữ liệu:

```mermaid
erDiagram
    COMPANY ||--o{ MATERIAL_GOODS : owns
    MATERIAL_GOODS ||--o{ UNIT : has
    COMPANY ||--o{ ALIAS : defines
    MATERIAL_GOODS ||--o{ QUERY : expected_result
    QUERY ||--o{ FEEDBACK : receives
```

## 2. Nếu không còn API thuế

API thuế hiện chỉ đóng vai trò cung cấp **mô tả hàng hóa thô trên dòng hóa đơn**. Generator benchmark thực tế chỉ cần:

| Field | Bắt buộc | Vai trò |
|---|---:|---|
| `id` | Có | ID dòng hóa đơn để truy vết |
| `saBillTaxID` | Nên có | Nhóm các dòng thuộc cùng hóa đơn |
| `description` | Có | Query đầu vào chính |
| `unitName` | Không | Bổ sung thông tin đơn vị tính |

Các field như số lượng, đơn giá, tiền thuế và thành tiền hiện không tham gia thuật toán matching.

### Schema snapshot nên lưu lại

```json
[
  {
    "id": "1cfe46e1-8571-489d-bc15-011cce49105c",
    "saBillTaxID": "0e0a554e-c92b-405f-9820-eb5d1352356a",
    "description": "Bút chì 2B CC30",
    "unitName": "Cái"
  }
]
```

Nên xử lý ngay khi còn quyền truy cập:

1. Xuất một snapshot chỉ giữ các field cần thiết.
2. Bỏ thông tin người bán, người mua, mã số thuế và dữ liệu nhạy cảm.
3. Ghi kèm `source`, khoảng ngày lấy dữ liệu, số record và SHA-256 checksum.
4. Lưu snapshot trong kho dữ liệu nội bộ có version, không phụ thuộc API.

Project hiện đã có snapshot local dạng này tại:

```text
benchmark/datasets/source/tax-material-goods-raw-2026-01-01_2026-08-19.json
```

Nếu sau này không còn API, dữ liệu test được tạo theo luồng:

```mermaid
flowchart LR
    A[Tax snapshot đã ẩn danh] --> C[Query gốc]
    B[Catalog nội bộ] --> D[Catalog mock]
    B --> E[Generator biến thể]
    E --> C
    D --> F[Benchmark]
    C --> F
```

Ưu tiên nguồn query theo thứ tự:

1. Snapshot mô tả thuế đã lưu.
2. Mô tả hóa đơn/chứng từ nội bộ nếu có quyền sử dụng.
3. Query synthetic sinh từ catalog nội bộ.

Khi sinh query từ catalog nội bộ, không copy nguyên tên vật tư. Phải bỏ dấu, dùng alias, đảo từ, thêm typo hoặc bỏ bớt thông tin để tránh label leakage.

Khoảng 10-20% query nên là sản phẩm không tồn tại trong catalog để mô phỏng dữ liệu thuế mới mà hệ thống nội bộ chưa khai báo.

## 3. Schema `catalog.json`

| Field | Kiểu | Bắt buộc | Ý nghĩa |
|---|---|---:|---|
| `id` | UUID | Có | ID vật tư |
| `companyId` | UUID | Có | Công ty sở hữu vật tư |
| `code` | String | Có | Mã vật tư |
| `name` | String | Có | Tên vật tư chuẩn |
| `type` | Integer | Không | Loại vật tư |
| `active` | Boolean | Có | Có được tìm kiếm không |
| `units` | Array | Có | Đơn vị chính và đơn vị quy đổi |

Một unit gồm `id`, `name`, `convertRate`, `formula`, `mainUnit`, `orderNumber`.

```json
[
  {
    "id": "1d58d39c-4bb4-4fb0-a3a5-b7ecb6eaf001",
    "companyId": "8b474b21-f215-4dd6-a353-9bdf18139001",
    "code": "TL027-X",
    "name": "Bút bi Thiên Long TL-027 màu xanh 0.5 mm",
    "type": 1,
    "active": true,
    "units": [
      {
        "id": "34fb141a-f739-4cbb-8b4b-2ac4d57d1001",
        "name": "Chiếc",
        "convertRate": 1,
        "formula": "*",
        "mainUnit": true,
        "orderNumber": 0
      }
    ]
  }
]
```

Có thể bổ sung `repositoryId`, `reponsitoryAccount`, `revenueAccount`, `expenseAccount` nếu cần mock đúng output kế toán.

## 4. Schema `aliases.json`

| Field | Kiểu | Ý nghĩa |
|---|---|---|
| `id` | UUID | ID alias |
| `companyId` | UUID/null | `null` là alias dùng chung |
| `alias` | String | Cách viết ngắn hoặc từ đồng nghĩa |
| `canonicalValue` | String | Giá trị chuẩn |
| `type` | String | `ABBREVIATION`, `SYNONYM`, `UNIT`... |
| `confidence` | Number | Mức tin cậy từ 0 đến 1 |

```json
[
  {
    "id": "021dd260-48f1-4c68-963b-f7ece4bca001",
    "companyId": null,
    "alias": "tl",
    "canonicalValue": "thien long",
    "type": "ABBREVIATION",
    "confidence": 1.0
  }
]
```

## 5. Schema `queries-*.json`

| Field | Kiểu | Bắt buộc | Ý nghĩa |
|---|---|---:|---|
| `queryId` | UUID | Có | ID mẫu test |
| `companyId` | UUID | Có | Company cần tìm |
| `rawDescription` | String | Có | Mô tả không chuẩn |
| `unitName` | String | Không | Đơn vị trên hóa đơn |
| `expectedMaterialGoodsId` | UUID/null | Có | Đáp án đúng; `null` nếu catalog không có |
| `split` | String | Có | `train`, `dev` hoặc `test` |
| `difficulty` | String | Không | `EASY`, `MEDIUM`, `HARD` |
| `transformations` | Array | Không | Các phép biến đổi đã dùng |

```json
[
  {
    "queryId": "34ef6636-d196-4fe9-9ca6-d567f87bb001",
    "companyId": "8b474b21-f215-4dd6-a353-9bdf18139001",
    "rawDescription": "but bi tl xanh 0.5mm",
    "unitName": "cai",
    "expectedMaterialGoodsId": "1d58d39c-4bb4-4fb0-a3a5-b7ecb6eaf001",
    "split": "test",
    "difficulty": "MEDIUM",
    "transformations": ["REMOVE_ACCENT", "USE_ALIAS"]
  }
]
```

Query open-set dùng:

```json
{
  "expectedMaterialGoodsId": null
}
```

Nghĩa là mô tả hợp lệ nhưng catalog không có vật tư tương ứng.

## 6. Schema `feedback.json`

Chỉ cần khi muốn đánh giá lựa chọn thật hoặc phát triển personalization.

| Field | Ý nghĩa |
|---|---|
| `queryId` | Query đã hiển thị |
| `companyId` | Company của query |
| `presentedCandidates` | Danh sách ID đã hiển thị theo thứ tự |
| `selectedMaterialGoodsId` | Vật tư người dùng chọn |
| `selectedRank` | Vị trí của vật tư được chọn |
| `top1Correct` | Top-1 có đúng không |

```json
{
  "queryId": "34ef6636-d196-4fe9-9ca6-d567f87bb001",
  "companyId": "8b474b21-f215-4dd6-a353-9bdf18139001",
  "presentedCandidates": [
    "1d58d39c-4bb4-4fb0-a3a5-b7ecb6eaf001",
    "1d58d39c-4bb4-4fb0-a3a5-b7ecb6eaf002"
  ],
  "selectedMaterialGoodsId": "1d58d39c-4bb4-4fb0-a3a5-b7ecb6eaf001",
  "selectedRank": 1,
  "top1Correct": true
}
```

## 7. Input và output gRPC hiện hành

Nguồn contract: `src/main/proto/material_matching.proto`. Engine có hai unary RPC `Match` và `SubmitFeedback`, không có REST matching endpoint trong repo này. Các JSON bên dưới minh họa protobuf JSON, không phải schema mock hay response REST của BE.

Metadata bắt buộc cho datasource: `routing-key: 133_1` (hoặc `133_2`, `200_1`, `200_2`). `routingKey` không nằm trong message body.

### 7.1. MatchRequest

```json
{
  "companyId": "8b474b21-f215-4dd6-a353-9bdf18139001",
  "descriptions": ["but bi tl xanh 0.5mm"],
  "userId": "user-example",
  "sourceSystem": "ebweb",
  "experimentKey": "invoice-or-draft-stable-key"
}
```

`experimentKey` là field additive/optional. Caller cần gửi key ổn định nếu tham gia A/B; thiếu key thì request vẫn theo global mode bình thường.

### 7.2. MatchResponse rút gọn

```json
{
  "results": {
    "but bi tl xanh 0.5mm": {
      "status": "SUGGESTED",
      "confidence": 0.97,
      "matched": {
        "score": 0.97,
        "rows": [
          {
            "materialGoodsId": "1d58d39c-4bb4-4fb0-a3a5-b7ecb6eaf001",
            "materialGoodsCode": "TL027-X",
            "materialGoodsName": "Bút bi Thiên Long TL-027 màu xanh 0.5 mm",
            "unitId": "6cfbeab8-67d4-4379-af15-3fa44e264001",
            "unitName": "Cái",
            "convertRate": 1,
            "mainUnit": true
          }
        ]
      },
      "candidates": [],
      "evaluationExposureId": "",
      "evaluationRequired": false
    }
  }
}
```

- `results` là map keyed bằng raw description, không phải list theo index; mô tả trùng trong cùng request dùng chung result/exposure. Caller muốn list theo dòng phải map lại bằng key.
- `matched` là group Top-1; `rows` giữ tất cả đơn vị tính của cùng vật tư, không phải các candidate khác nhau.
- `candidates` chứa tối đa 4 group tương tự, tổng cộng tối đa 5 vật tư.
- `confidence` là điểm ranking, không phải xác suất tuyệt đối.
- Có candidate thì Engine trả `SUGGESTED`, không tự trả `AUTO_MATCHED` theo confidence. Empty description/catalog trả `UNMATCHED`; UUID company sai định dạng gây lỗi RPC.
- Ngoài experiment, exposure ID rỗng/required false (protobuf JSON có thể omit field default). Trong experiment, non-exact có candidate yêu cầu rating; không trả variant về client.
- `MaterialGoodsRow` còn có repository/account/formula/order fields; tên protobuf `reponsitory_account` giữ nguyên lỗi chính tả để tương thích DTO.

### 7.3. MappingFeedbackRequest

```json
{
  "companyId": "8b474b21-f215-4dd6-a353-9bdf18139001",
  "userId": "user-example",
  "invoiceId": "invoice-example",
  "externalItemId": "invoice-line-example",
  "rawInput": "but bi tl xanh 0.5mm",
  "selectedMaterialGoodsId": "1d58d39c-4bb4-4fb0-a3a5-b7ecb6eaf001",
  "presentedCandidates": ["1d58d39c-4bb4-4fb0-a3a5-b7ecb6eaf001"],
  "evaluationExposureId": "exposure-id-returned-by-match",
  "feedbackEventId": "invoice-line-save-version-stable-key",
  "top1Rating": "CORRECT"
}
```

Gửi sau khi transaction chứng từ commit. `presentedCandidates` phải chứa Top-1 và candidate IDs đúng thứ tự đã hiển thị; không chỉ gửi alternatives. `top1Rating` có `TOP1_RATING_UNSPECIFIED`, `CORRECT`, `INCORRECT`; report primary chỉ nhận rating hợp lệ và candidate list khớp exposure. Engine tính selected rank từ vị trí ID trong list, không nhận `selectedRank` hoặc `top1Correct` của mock schema mục 6.

Feedback history vẫn ghi raw input và ID nghiệp vụ vào SQL; chỉ evaluation JSONL được HMAC privacy. ACK `success=true` có thể chỉ nghĩa evaluation logged khi history save lỗi, không bảo đảm hai nơi cùng ghi hoặc SQL history dedup. Chi tiết nằm trong [online evaluation](online-semantic-search-evaluation.md).

## 8. Cách tự generate query

Từ tên chuẩn trong catalog, áp dụng ngẫu nhiên các phép biến đổi:

| Transformation | Ví dụ |
|---|---|
| `LOWERCASE` | `Bút Bi` -> `bút bi` |
| `REMOVE_ACCENT` | `bút bi` -> `but bi` |
| `USE_ALIAS` | `Thiên Long` -> `TL` |
| `REORDER_TOKEN` | `bút bi xanh` -> `xanh bút bi` |
| `REMOVE_WORD` | Bỏ thương hiệu hoặc từ phụ |
| `TYPO` | `thien long` -> `thien lon` |
| `UNIT_CONVERT` | `1 kg` -> `1000 g` |
| `ADD_NOISE` | Thêm `_`, `-` hoặc mã dòng |

Phải tạo hard negative gần giống đáp án:

```text
Đúng : Bút bi TL-027 xanh 0.5 mm
Sai  : Bút bi TL-027 đỏ 0.5 mm
Sai  : Bút bi TL-027 xanh 0.7 mm
Sai  : Bút gel TL-027 xanh 0.5 mm
```

Khoảng 10-20% query nên là open-set để kiểm tra trường hợp catalog thiếu sản phẩm.

## 9. Ràng buộc khi mock

- UUID phải ổn định giữa catalog, query và feedback.
- `companyId` của query phải khớp catalog.
- Mỗi vật tư active phải có một main unit.
- Code nên duy nhất trong cùng company.
- Không chỉ copy nguyên tên catalog để làm query test.
- Test phải có sản phẩm gần giống nhưng khác model, màu hoặc kích thước.
- Chia `train/dev/test` theo nhóm sản phẩm, tránh cùng một model xuất hiện ở cả train và test.
- Lưu `transformations` để biết hệ thống yếu ở loại dữ liệu nào.

## 10. Hiện trạng và khó khăn

Artifact ngoài Git `target/full-reindex-watermark.json` ghi generation `000002` đạt READY ngày 05/09/2026, với `54.777` active documents (GR1 `21.814`, GR2 `32.963`). Đây là snapshot lịch sử local, không xác nhận count/alias runtime hiện tại. Benchmark committed dùng catalog giả `875` vật tư và train/dev/test `556/166/153`, không dùng trực tiếp catalog `54.777` để báo Accuracy@1.

Khó khăn khi tự sinh dữ liệu:

- Mock quá đơn giản làm metric cao giả tạo.
- Thiếu hard negative khiến không kiểm tra được khả năng phân biệt quy cách.
- Thiếu open-set khiến hệ thống luôn giả định catalog có đáp án.
- Dữ liệu synthetic không thể thay hoàn toàn lỗi nhập liệu của người dùng thật.

Tối thiểu chỉ cần `catalog.json` và `queries-test.json` để chạy đánh giá matching. Alias và feedback có thể bổ sung sau.
