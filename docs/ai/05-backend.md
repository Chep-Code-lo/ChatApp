# Hướng dẫn đọc backend

| Thành phần | Trách nhiệm |
|---|---|
| `ai/controller/AiController`, `ai/dto/AiDto` | Nhận principal do Spring Security cấp, kiểm tra cấu trúc, giới hạn và kiểu enum. |
| `ai/service/AiService` | Chọn nhánh xử lý, kiểm tra consent, chuẩn bị phạm vi, điều phối provider, quyết định trả trích dẫn và chặn truyền dữ liệu không hợp lệ. |
| `ai/service/AiText`, `AiEvidence`, `ScamSignals` | Bảo vệ nhãn, cắt ngữ cảnh, đối chiếu nguồn, phát hiện rủi ro cục bộ. |
| `ai/repository/AiContextRepository`, `ChatSearch` | JdbcClient chiếu đúng trường cần thiết, truy vấn có giới hạn và đối chiếu một lô sau suy luận. |
| `ai/provider`, `ai/config` | Một HTTP client dùng lại, đọc cấu hình đã xác thực, kiểm soát đồng thời, quota, deadline, cache và mã lỗi. |
| `chat/service/ChatCursor`, `ConversationService` | Tạo và xác minh mốc chưa đọc, không thêm một vòng lấy dữ liệu Android. |
| `translation/service/TranslationService` | Duy trì API GET/POST cũ và phân luồng theo mode. Không dùng cache dịch chuẩn làm kết quả LLM. |

## Giới hạn

Dùng JSON trực tiếp với model tương thích. Không có công cụ gọi hàm, truy cập SQL do mô hình tạo, bộ nhớ dài hạn hoặc cơ sở dữ liệu vector. Thao tác đọc của repository kết thúc trước khi chờ HTTP. JPA open-in-view tắt. Provider từ chối giao dịch đang mở.

RAG dùng dữ liệu từ cơ sở hiện tại và truy xuất từ khóa. Từ lóng chưa có trong từ điển hoặc nội dung ngoài cửa sổ ứng viên có thể bị bỏ sót. Mốc ngày theo Việt Nam. So khớp người phụ trách chỉ tự gán ID nếu tác giả nguồn nhận việc rõ ràng bằng mẫu câu đã biết. Hạn phải xuất hiện nguyên văn trong nguồn. Mô hình có thể diễn giải sai dù ID hợp lệ. Phải xem lại nguồn trước khi ra quyết định.

Chạy bằng Maven và Compose theo [hướng dẫn triển khai](11-deployment.md). Xem [API](03-api-contract.md), [cấu hình provider](07-provider-configuration.md) và [kiểm thử](09-testing.md).
