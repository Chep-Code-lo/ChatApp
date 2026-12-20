# Cấu hình dịch vụ AI

Spring đọc các biến môi trường qua `backend/src/main/resources/application.properties`. Compose chuyển biến từ `.env` vào riêng container backend. Khi chạy Maven hoặc JAR, đặt biến trong môi trường của tiến trình Java. Không đưa khóa vào APK, log, lịch sử terminal hoặc repository. Chỉ dùng endpoint đã được phê duyệt cho dữ liệu tin nhắn.

## Kết nối

1. Giữ `AI_ENABLED=false` khi chưa có nhà cung cấp. Backend vẫn khởi động, module AI không tạo HTTP client và không tự tìm endpoint công cộng.
2. Khai báo `AI_BASE_URL`, `AI_MODEL` và `AI_API_KEY` từ kho bí mật của môi trường triển khai. Base URL cần dùng HTTPS. HTTP chỉ dành cho máy cục bộ qua `localhost`, `127.0.0.1` hoặc `[::1]`. Không gắn tài khoản, query hay fragment vào URL. Backend tắt redirect. Trong Docker, loopback trỏ về chính container.
3. Chọn API, giới hạn và ngôn ngữ mà chính model đã được kiểm tra hỗ trợ. Bật `AI_ENABLED=true` rồi khởi động lại backend. Người dùng vẫn phải cấp quyền trong ứng dụng.
4. Kiểm tra cài đặt Compose bằng `docker compose --profile backend config --quiet`. Không xuất toàn bộ kết quả `config` vì lệnh có thể hiển thị biến bí mật. Tại môi trường thử, gửi yêu cầu viết lại với văn bản tổng hợp và tài khoản đã đồng ý. Tham khảo [hợp đồng API](03-api-contract.md). Không dùng tin nhắn thật để thử kết nối.

| Biến | Mặc định | Ý nghĩa |
| --- | --- | --- |
| `AI_BASE_URL` | trống | Ví dụ `https://provider.example/gateway` và `https://provider.example/gateway/v1/` cùng tạo tiền tố `/gateway/v1`. Không thêm đường dẫn phương thức. |
| `AI_API_KEY`, `AI_MODEL` | trống | Gửi khóa qua Bearer và tên model trong JSON. Trạng thái đã cấu hình chỉ xác nhận đủ trường và URL hợp lệ, chưa xác minh quyền tài khoản từ xa. |
| `AI_API_MODE` | `CHAT_COMPLETIONS` | Gửi `/v1/chat/completions` với `messages`. Chọn `RESPONSES` để dùng `/v1/responses` với `instructions` và `input`. |
| `AI_JSON_MODE` | `JSON_OBJECT` | Dùng `response_format` hoặc `text.format`. Chọn `TEXT` nếu model không hỗ trợ trường này. Kết quả vẫn phải là đúng một JSON object, được kiểm tra theo từng tính năng. Không yêu cầu JSON Schema. |
| `AI_COMPLETION_TOKEN_PARAM` | `MAX_COMPLETION_TOKENS` | Đặt `MAX_TOKENS` cho API Chat Completions cũ. Responses luôn dùng `max_output_tokens`. |
| `AI_TEMPERATURE` | trống | Để trống để bỏ trường này. Khi model hỗ trợ có thể đặt từ 0 đến 2. |
| `AI_FALLBACK_MODEL` | trống | Chỉ gọi thêm một lần cùng nhà cung cấp nếu model chính trả HTTP 404, còn thời gian và quyền vẫn hợp lệ. |
| `AI_LANGUAGES` | `vi,en,zh-Hans,zh-Hant,ja,ko,fr,th` | Danh sách mã ngôn ngữ phân cách bằng dấu phẩy. Giới hạn theo model thực tế. |
| `AI_CONNECT_TIMEOUT_MS`, `AI_REQUEST_TIMEOUT_MS` | 3000, 30000 | Thời gian kết nối và tổng thời gian dành cho lớp provider, gồm chờ lượt, đọc body và model dự phòng. |
| `AI_MAX_CONCURRENT_REQUESTS`, `AI_MAX_QUEUE_SIZE` | 4, 16 | Số yêu cầu xử lý song song và số chỗ chờ. Chỗ chờ dùng thread servlet sẵn có trên một instance. |
| `AI_MAX_INPUT_TOKENS`, `AI_MAX_OUTPUT_TOKENS` | 6000, 1000 | Ước lượng đầu vào theo số byte UTF-8 của chỉ dẫn và dữ liệu gửi cho model, cộng 64 đơn vị dự phòng cho định dạng hội thoại. Đây là dự toán bảo thủ với tokenizer theo byte. Số token thực tế có thể khác. |
| `AI_DAILY_TOKEN_BUDGET` | 300000 | Mỗi người mỗi ngày UTC. Tạm trừ dự toán đầu vào và mức đầu ra tối đa trước khi gửi, điều chỉnh theo `usage.total_tokens` nếu có. Khi nhà cung cấp không báo hoặc gặp lỗi, giữ dự toán để tránh vượt hạn mức. |
| `AI_RATE_LIMIT_PER_MINUTE`, `AI_RATE_LIMIT_PER_DAY` | 10, 100 | Cửa sổ cố định theo UTC, tính lượt tạo mới. Các yêu cầu dùng lại kết quả không bị tính thêm lượt tạo. |
| `AI_CACHE_ENABLED`, `AI_CACHE_MAX_ENTRIES`, `AI_CACHE_TTL_SECONDS` | true, 1000, 300 | LRU phân đoạn trong RAM. Kiểm tra hết hạn mỗi lần đọc, quét dọn mỗi phút. Không cache kết quả lớn hơn 32 KiB. |
| `AI_SUMMARY_MAX_MESSAGES`, `AI_RAG_TOP_K` | 200, 10 | Số tin nhắn tối đa để tóm tắt và số nguồn truy xuất. |
| `AI_SMART_REPLY_CONTEXT_MESSAGES`, `AI_TRANSLATION_CONTEXT_MESSAGES` | 8, 8 | Số tin nhắn ngữ cảnh tối đa khi gợi ý và dịch. |

Tắt riêng từng tính năng với `AI_SUMMARY_ENABLED`, `AI_RAG_ENABLED`, `AI_WRITING_ENABLED`, `AI_SMART_REPLY_ENABLED`, `AI_TRANSLATION_ENABLED` hoặc `AI_SAFETY_ENABLED`. Mặc định từng cờ là `true` nhưng vẫn phụ thuộc công tắc chung. Nhà cung cấp dịch thông thường tiếp tục dùng `TRANSLATION_URL` và `TRANSLATION_API_KEY`.

## Vận hành và giới hạn

- Mỗi instance dùng một JDK HTTP client. Chỉ một yêu cầu tương đương cùng tài khoản, phạm vi, phiên bản quyền, nội dung và model đi ra ngoài. Cache lưu kết quả đã kiểm tra với khóa băm. Khi vẫn còn quyền, request lặp lại có thể dùng cache ngay cả lúc dịch vụ ngoài tạm dừng.
- Server gửi `store=false` và không cấp công cụ thực thi. Cần đối chiếu chính sách lưu dữ liệu của nhà cung cấp trước khi bật, vì tham số này không đảm bảo mọi nhà cung cấp đều ngừng lưu log.
- HTTP 401/403 yêu cầu kiểm tra khóa hoặc model. HTTP 408/504 và quá hạn trả `AI_PROVIDER_TIMEOUT`. HTTP 429 trả `AI_RATE_LIMITED` kèm `Retry-After`. Các lỗi mạng và 5xx khác trả `AI_PROVIDER_UNAVAILABLE`. Kết quả HTML, JSON sai, thiếu trường hoặc bị cắt trả `AI_INVALID_RESPONSE`. Không tự gửi lại khi có rủi ro tính phí trùng.
- Sau 5 lỗi liên tiếp, tạm ngừng 30 giây rồi thử qua một yêu cầu mới. Nếu bị giới hạn từ xa, ngừng theo `Retry-After` hoặc 60 giây. Có thể bật DEBUG riêng cho `com.example.chatapp.ai.provider.OpenAiCompatibleProvider` để xem tính năng, trạng thái, thời gian provider và tổng token khi được báo. Không bật log HTTP body hay header.
- Hạn mức và cache nằm trong RAM, đặt lại khi khởi động. Thiết kế theo một instance của dự án. Nếu chạy nhiều bản sao, phải bố trí hạn mức dùng chung trước khi dùng các giá trị này làm trần chi phí toàn hệ thống.
- Chạy kiểm thử độc lập ở thư mục `backend` với `mvn -B -ntp -Dtest=OpenAiCompatibleProviderTest test`. Bộ này dùng máy chủ HTTP loopback và dữ liệu tổng hợp. Xem [đo hiệu năng provider](10b-provider-performance.md).
