# Triển khai, kiểm tra và hoàn tác

Chưa có thao tác triển khai VPS cho thay đổi này. Dùng môi trường thử riêng và dữ liệu tổng hợp. Nếu frontend trỏ một tên miền cố định, chỉ kiểm thử toàn tuyến trên bản debug đã cấu hình cho máy chủ thử được phép. Không dùng khóa AI trong Android hoặc Git.

## Cơ sở dữ liệu

1. Sao lưu MySQL, uploads và cấu hình vận hành theo hướng dẫn trong README. Kiểm tra khôi phục trên máy riêng. Với volume rỗng, Compose nạp schema.sql. Với volume cũ chỉ áp dụng [migration tăng dần](../../database/migrations/20261221_ai_preferences.sql) một lần theo [hướng dẫn MySQL](04-database.md). Không chạy lại schema.sql.
2. Triển khai backend với AI_ENABLED=false trước. Cấu hình các biến hiện có DB_URL, DB_USER, DB_PASSWORD, SESSION_JWT_KEY và OTP_HMAC_KEY. Giữ ổn định các khóa phiên và OTP qua các lần cập nhật. Không thay khóa đang dùng bằng khóa thử.
3. Điền thêm các biến AI trong .env.example vào bản .env riêng. Nếu có .env sẵn, chỉ bổ sung khóa còn thiếu. Maven không tự nạp .env.

```dotenv
AI_ENABLED=false
AI_BASE_URL=https://provider.example/v1
AI_API_KEY=
AI_MODEL=
AI_API_MODE=CHAT_COMPLETIONS
AI_JSON_MODE=JSON_OBJECT
AI_CONNECT_TIMEOUT_MS=3000
AI_REQUEST_TIMEOUT_MS=30000
AI_MAX_CONCURRENT_REQUESTS=4
AI_MAX_QUEUE_SIZE=16
AI_RATE_LIMIT_PER_MINUTE=10
AI_RATE_LIMIT_PER_DAY=100
AI_DAILY_TOKEN_BUDGET=300000
```

Thay tên miền ví dụ bằng base URL riêng, nhập model và khóa do quản trị viên cấp qua secret của môi trường. Nếu chỉ hỗ trợ Responses, dùng AI_API_MODE=RESPONSES. Chọn AI_LANGUAGES theo model đã thử nghiệm. Xem [đầy đủ cờ, TTL, chế độ token và nhiệt độ](07-provider-configuration.md). Dùng AI_WRITING_ENABLED, AI_SMART_REPLY_ENABLED, AI_TRANSLATION_ENABLED, AI_SUMMARY_ENABLED, AI_RAG_ENABLED và AI_SAFETY_ENABLED để tắt từng nhánh LLM. Kiểm tra LOCAL vẫn hoạt động.

## Chạy từ mã nguồn

Trong PowerShell tại gốc dự án, dùng JDK 21 và Maven. Các biến môi trường phải trỏ đúng DB thử. Backend có tệp cũ được Git theo dõi dưới target, nên chạy Maven trong bản sao tạm nếu cần giữ cây làm việc sạch.

```powershell
Set-Location backend
mvn -B -ntp clean verify
java -jar target/chatapp-backend-0.0.1-SNAPSHOT.jar
```

Từ gốc dự án có thể dùng Docker Compose thay cho Maven.

```sh
docker compose --profile backend config --quiet
docker compose --profile backend up -d --build
docker compose --profile backend ps
docker compose exec backend curl -fsS http://127.0.0.1:8080/internal/health
```

Khi thay đổi AI_ENABLED hoặc các biến khác, tạo lại container backend bằng `docker compose --profile backend up -d --no-deps --force-recreate backend` sau khi kiểm tra DB đang chạy. Chỉ restart container cũ sẽ giữ nguyên môi trường. Tránh khởi động lại khi có cuộc gọi.

## Kiểm tra sau triển khai

Bật AI_ENABLED=true trên môi trường thử, xác thực bằng một phiên thử, GET settings, chọn đồng ý qua UI, rồi POST rewrite một câu vô hại theo [hợp đồng](03-api-contract.md). Xác nhận lần đầu có kết quả và lần lặp có cached=true nếu cache bật. available chỉ phản ánh cấu hình, không kiểm tra API key từ xa. Thử thu hồi quyền, một lần quá hạn và một lần trả 429. Kiểm tra đăng nhập, gửi nhận và call vẫn dùng được. Không log nội dung khi chẩn đoán.

## Rollback

Tắt cờ chức năng gặp vấn đề hoặc AI_ENABLED, tạo lại riêng backend, xác minh health và chat. Nếu cần khôi phục image đã lưu trước nâng cấp và bản Android tương ứng. Giữ bảng tùy chọn vì bản cũ không dùng bảng này. Không xóa volume. Với nhiều instance, giới hạn và cache là riêng từng tiến trình, nên cấu hình hạn mức tổng hợp tương ứng.
