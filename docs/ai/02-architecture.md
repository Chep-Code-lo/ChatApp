# Kiến trúc và vòng đời yêu cầu

```mermaid
flowchart LR
    A[Chat cá nhân và nhóm] --> B[ChatAi và ChatData]
    B -->|Bearer và JSON| C[SecurityConfig và RequestLimits]
    C --> D[AiController]
    C --> E[TranslationController]
    E --> F[TranslationService]
    F -->|STANDARD| G[TranslationRepository và LibreTranslate]
    F -->|AI hoặc AUTO| H[AiService]
    D --> H
    H --> I[AiContextRepository]
    I --> J[(MySQL 8.4)]
    H --> K[AiEvidence và AiText]
    K --> L[OpenAiCompatibleProvider]
    L --> M[Cache TTL và single flight]
    M -->|Chưa có kết quả| N[Kiểm tra quyền và quota]
    N --> O[AI API đã cấu hình]
    O --> P[Kiểm tra JSON và nguồn]
    P --> Q[Kiểm tra lại quyền]
    M -->|Có kết quả| Q
    Q --> B
```

Ứng dụng gọi REST qua lớp xác thực có sẵn. Request AI độc lập với giao dịch gửi tin, fan-out WebSocket và tải tệp. Một yêu cầu tổng hợp tạo tối đa một kết quả mới. Chỉ lỗi 404 của model mới có thể dùng bí danh dự phòng được cấu hình. Không tự chuyển nhà cung cấp.

## Lựa chọn đầu vào

| Tác vụ | Dữ liệu và cách xử lý |
|---|---|
| Viết | Đọc lựa chọn tài khoản. Chỉ gửi nháp đã thay các đoạn cần bảo toàn bằng nhãn. Kết quả không đủ nhãn, đảo thứ tự hoặc tự thêm số bị từ chối. |
| Trả lời | Chọn tối đa 8 tin mặc định, kết thúc tại tin đích. Kiểm tra ba phương án, ngôn điệu và trùng lặp. |
| Dịch | Lời gọi cũ tiếp tục dùng cache MySQL. AI dùng bản gốc lấy theo ID, cộng tối đa 7 tin trước đó khi cấu hình cửa sổ là 8. Cùng ngôn ngữ trả nguyên văn. AUTO chỉ dự phòng khi đã cho phép và quyền vẫn hợp lệ. |
| Tóm tắt | Lọc phạm vi trong SQL, đọc thêm một dòng để phát hiện giới hạn. Ưu tiên đoạn gần nhất, trả số tin thực và cờ cắt. Không chia nhiều lượt làm tăng chi phí. |
| Hỏi đáp | Chuẩn hóa câu hỏi, phân tích hôm qua/hôm nay, người hỏi và từ đồng nghĩa. FULLTEXT ngram lấy ứng viên có giới hạn, xếp hạng trong Java, loại trùng và chọn K. Tin được chọn trực tiếp dùng cửa sổ tới tin đó. Câu tìm kiếm có thể trả trích dẫn ngay. |
| An toàn | Chỉ đọc tin được phép. Nhận diện tín hiệu tại máy chủ, không mở URL. Nếu người dùng yêu cầu và đủ điều kiện, mô hình chỉ bổ sung mã cảnh báo thuộc danh sách cho phép. Không có lệnh khóa, xóa hoặc báo cáo tự động. |

## Tóm tắt chưa đọc

```mermaid
sequenceDiagram
    participant A as Android
    participant C as ConversationService
    participant I as AiService
    participant D as MySQL
    A->>C: GET chi tiết
    C->>D: Đọc trạng thái và thành viên trong cùng snapshot
    C-->>A: unreadCount và unreadToken ký theo user, chat, hai đầu mốc và hạn
    A->>C: PUT read theo cơ chế cũ
    A->>I: POST summary UNREAD và token
    I->>I: Kiểm chữ ký, phạm vi và thời hạn 30 phút
    I->>D: Đọc tin của người khác trong cửa sổ còn được phép
    I-->>A: Tóm tắt riêng và nguồn đã kiểm tra
```

Thiếu token thì chỉ dùng mốc chưa đọc hiện tại trên máy chủ. Token không cấp quyền đọc. Mỗi lần dùng đều kiểm tra tư cách thành viên. Không cập nhật unread_count từ API AI.

## Cache và nhất quán

Khóa băm gồm tài khoản, tác vụ, revision quyền, phạm vi, ID và revision tác giả, payload đầy đủ của model và chỉ dẫn. Đổi nội dung, ngôn ngữ, model, prompt hoặc tập nguồn làm thay đổi khóa. Bộ nhớ giới hạn theo phân đoạn và TTL, không lưu lịch sử AI. Chỉ lưu JSON vượt qua kiểm tra. Gọi đồng thời cùng khóa dùng chung kết quả, từng người gọi phải kiểm tra lại dữ liệu trước khi trả. Thay đổi quyền khiến kết quả cũ bị từ chối ngay cả khi mục cache chưa hết hạn. Khi nguồn mất quyền, không lấy nội dung cache thay thế. Lỗi đi qua ApiException và GlobalExceptionHandler, Android giữ bản nháp và cho phép thử lại.
