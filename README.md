# ChatApp backend

Backend chạy trên Java 21, Spring Boot và MySQL 8.4. REST dùng tiền tố `/api/v1`. WebSocket dùng `/ws` và nhận `Authorization: Bearer <accessToken>` ngay khi bắt tay.

## Trợ lý AI NexaChat

Năm chức năng AI gồm soạn thảo, gợi ý trả lời, tóm tắt, hỏi lịch sử chat và kiểm tra an toàn. Dịch tin nhắn dùng LibreTranslate riêng, chỉ chạy khi người dùng yêu cầu. AI mặc định tắt và khóa provider chỉ nằm ở backend. Với MySQL đang có dữ liệu, áp dụng [migration tùy chọn riêng tư](database/migrations/20261221_ai_preferences.sql) trước khi dùng bản mới.

Android gọi [REST API](backend/src/main/java/com/example/chatapp/ai/controller/AiController.java) qua phiên đăng nhập hiện có. [AiService](backend/src/main/java/com/example/chatapp/ai/service/AiService.java) điều phối truy vấn, gọi provider và kiểm tra lại nguồn. [AiContextRepository](backend/src/main/java/com/example/chatapp/ai/repository/AiContextRepository.java) lọc tin theo tư cách thành viên và quyền chia sẻ. Xem thêm [kiểm thử tích hợp](#kiểm-thử-tích-hợp), [cấu hình và khôi phục](#cấu-hình-ai) và [kịch bản demo](#thử-gợi-ý-trả-lời).

### Cấu hình AI

1. Lưu `AI_BASE_URL`, `AI_API_KEY` và `AI_MODEL` trong môi trường backend. Đặt `AI_API_MODE` thành `CHAT_COMPLETIONS` hoặc `RESPONSES` theo provider. Tham khảo [.env.example](.env.example) để chọn tính năng, thời hạn chờ và ngân sách.
2. Đặt `AI_ENABLED=true` rồi tạo lại container bằng `docker compose --profile backend up -d --no-deps backend` nếu dùng Compose. Dùng `GET /api/v1/ai/settings` với Bearer token để kiểm tra cấu hình. Thử viết lại một bản nháp không chứa thông tin riêng tư để kiểm tra kết nối thật.
3. Để tắt AI, đặt `AI_ENABLED=false` và áp dụng lại cấu hình. Có thể tắt riêng gợi ý bằng `AI_SMART_REPLY_ENABLED=false`. Không cần xóa bảng lưu tùy chọn. Dịch bằng LibreTranslate dùng cấu hình riêng.

### Thử gợi ý trả lời

- Dùng hai tài khoản thử trong cùng cuộc trò chuyện. Bật AI và quyền dùng ngữ cảnh trên máy người nhận. Người gửi tự quyết định có cho phép dùng nội dung của họ hay không.
- Gửi một câu hỏi văn bản được phép chia sẻ, mở **Gợi ý trả lời** rồi chọn một câu. Gợi ý được chèn vào bản nháp để chỉnh sửa. Ứng dụng chỉ gửi khi người dùng bấm gửi.
- Thử lại với ảnh, ghi âm, tin chuyển tiếp và văn bản không được chia sẻ. Ứng dụng giải thích vì sao không thể gợi ý cho tin đó và không lấy một tin cũ thay thế. API `POST /api/v1/conversations/{id}/ai/replies` trả `AI_CONTEXT_EMPTY` khi tin đích trong phòng không đủ điều kiện, `AI_CONSENT_REQUIRED` khi chính người yêu cầu chưa bật AI và `AI_ACCESS_DENIED` khi không được đọc phòng hoặc tin không thuộc phòng.
- Tóm tắt **Hôm nay** và **Chọn khoảng ngày** cùng theo giờ Việt Nam (UTC+7). Khoảng thời gian bắt đầu lúc 00:00 ngày đầu và kết thúc ngay trước 00:00 ngày kế tiếp ngày cuối.

## Nâng cấp thông báo và cuộc gọi

Nguồn schema duy nhất là [database/schema.sql](database/schema.sql). Với MySQL đã có dữ liệu, sao lưu trước rồi chỉ áp dụng các thay đổi còn thiếu. Không chạy lại toàn bộ file. Trước khi nâng cấp backend, kiểm tra hai bảng `call_rooms`, `call_room_members`, cột `users.cover_file_id` cùng khóa ngoại `fk_user_cover` và bảng `user_blocks`. Sau khi nâng cấp backend, cài bản Android tương ứng.

- Chuông thông báo đọc `GET /api/v1/friend-activity`. Ba giá trị `view` là `all`, `received` và `sent`. Thông báo từ chối chỉ hiển thị cho người đã từ chối. Dấu đã xem được lưu riêng cho từng tài khoản trên máy.
- `GET /api/v1/conversations/{id}/call-history` trả cuộc gọi đã kết thúc, gồm cả dữ liệu thoại 1–1 cũ. Lịch sử cuộc gọi dùng con trỏ phân trang riêng và không thay đổi trạng thái đọc tin nhắn.
- Thoại 1–1 dùng `/api/v1/calls`. Video 1–1 giữa bạn bè và các cuộc gọi nhóm dùng `/api/v1/call-rooms`. Android nhận sự kiện `room.incoming`, `room.changed` và `room.signal` qua WebSocket. Cần cấu hình ICE và TURN như mục bên dưới. Mỗi máy kết nối WebRTC tới từng người còn lại, tối đa 6 người cùng tham gia.
- Lời mời vào phòng hiện khi ứng dụng đang mở hoặc kết nối lại trong 30 giây. Phòng nhóm và video chưa có thông báo đẩy khi ứng dụng đóng. Khi Android chuyển ứng dụng xuống nền, máy rời phòng và giải phóng camera cùng mic. Xoay màn hình giữ phiên hiện tại.
- Khi kiểm tra trên nhiều thiết bị, dùng hai tài khoản bạn bè để thử thoại và video, rồi thêm người thứ ba vào nhóm. Kiểm tra cả chuyển camera, tắt mic, người khởi tạo rời trước, thiết bị mất mạng, từ chối và lịch sử sau khi mở lại đoạn chat.

## Khởi động bằng Docker Compose

1. Từ thư mục gốc, tạo `.env` dựa trên [.env.example](.env.example) nếu chưa có. Nếu đã có, giữ các giá trị đang dùng và bổ sung biến còn thiếu. Không đưa mật khẩu hoặc tệp tài khoản dịch vụ vào Git.
2. Đặt hai mật khẩu riêng cho `MYSQL_ROOT_PASSWORD` và `DB_PASSWORD`. Giữ `DB_NAME=chat_app` khi khởi tạo từ [database/schema.sql](database/schema.sql). Đặt hai khóa ngẫu nhiên khác nhau cho `SESSION_JWT_KEY` và `OTP_HMAC_KEY`. Mỗi khóa là chuỗi Base64 của ít nhất 32 byte. Có thể chạy lệnh sau hai lần trong PowerShell 7 để tạo hai giá trị.

   ```powershell
   [Convert]::ToBase64String([Security.Cryptography.RandomNumberGenerator]::GetBytes(32))
   ```

3. Cấu hình SMTP trước khi thử đăng ký và đặt lại mật khẩu. Sau đó khởi động dịch vụ.

   ```powershell
   docker compose --profile backend config --quiet
   docker compose --profile backend up --build -d
   docker compose --profile backend ps
   docker compose logs --tail=100 backend
   ```

Compose chỉ khởi tạo schema khi volume MySQL còn mới. Với volume cũ, kiểm tra bảng, khóa ngoại và trigger trước khi chạy. Hibernate dùng `validate`. Không chạy lại toàn bộ script trên dữ liệu đang dùng. Lệnh `docker compose up -d mysql` vẫn hỗ trợ chạy riêng MySQL.

Mặc định cổng MySQL 3306 và backend 8080 chỉ được công bố trên loopback của máy chủ. Kiểm tra sức khỏe bên trong container bằng `GET /internal/health`. Phản hồi chỉ có `status` với giá trị `UP` hoặc `DOWN`, dựa trên kết nối cơ sở dữ liệu và thư mục upload. Endpoint này chỉ nhận kết nối loopback. Khi triển khai, cấu hình HTTPS và WSS, chuyển tiếp WebSocket Upgrade và chặn đường dẫn `/internal/*` ở proxy.

## Chạy trực tiếp

Cài JDK 21, Maven, MySQL 8.4, FFmpeg và ffprobe có trong PATH. Với MySQL đã có schema, xuất các biến môi trường vào tiến trình Java hoặc cấu hình trong IDE. Maven không tự nạp tệp `.env` của Compose. Đặt `DB_URL` nếu địa chỉ khác `jdbc:mysql://localhost:3306/chat_app?connectionTimeZone=UTC`. Thư mục `UPLOAD_DIR` cần cho phép tài khoản chạy Java đọc và ghi.

```powershell
Set-Location backend
mvn -B -ntp verify
java -jar target/chatapp-backend-0.0.1-SNAPSHOT.jar
```

## Dịch vụ và giới hạn

| Chức năng | Biến cấu hình và hành vi |
| --- | --- |
| Phiên đăng nhập và OTP | Giữ ổn định hai khóa qua các lần khởi động. Đặt `OTP_SMTP_HOST`, `OTP_SMTP_PORT`, `OTP_SMTP_USERNAME`, `OTP_SMTP_PASSWORD`, `OTP_SMTP_FROM` cho SMTP hỗ trợ STARTTLS. Giá trị host `false` tắt gửi email. |
| Media | Dockerfile cài FFmpeg và ffprobe. Tệp và thumbnail nằm trong volume `uploads`. Mặc định tối đa hai tiến trình media và một worker thumbnail. Đặt `APP_MEDIA_PROCESSES` khi chạy Java trực tiếp nếu đã đo tài nguyên. |
| Gọi thoại | Đặt `STUN_URL`, `TURN_URL` và `TURN_SECRET` của hạ tầng WebRTC. Thiếu cấu hình ICE dùng được thì API trả 503. TURN cấp thông tin xác thực tạm thời. |
| FCM | Với Compose, đặt JSON tài khoản dịch vụ ở `backend/.secrets/firebase.json` và đặt `FCM_SERVICE_ACCOUNT=/run/chatapp/firebase.json`. Với Java trực tiếp, dùng đường dẫn trên máy. Để trống sẽ tắt push. |
| Dịch | `TRANSLATION_URL` là URL POST đầy đủ của dịch vụ đã được phê duyệt, hỗ trợ JSON theo định dạng LibreTranslate. `TRANSLATION_API_KEY` tùy chọn. Chỉ bật khi được phép gửi nội dung tin nhắn tới dịch vụ đó. Khi chưa cấu hình, bản dịch đã lưu vẫn đọc được và yêu cầu dịch mới trả 503. |
| Kết nối MySQL | `DB_POOL_MIN` mặc định 2, `DB_POOL_MAX` mặc định 10. Hạn mức gửi, registry WebSocket và tiến trình nền được thiết kế cho một instance. |

## Kiểm thử tích hợp

Chỉ dùng schema thử nghiệm có thể bỏ sau khi chạy. Nạp schema mới cho từng tên bằng một bản sao SQL đã thay tên cơ sở dữ liệu trong `CREATE DATABASE` và `USE`. Không trỏ các biến test vào cơ sở dữ liệu người dùng. Xem số test bị bỏ qua trong kết quả Maven.

| Bộ test | Cấu hình |
| --- | --- |
| Chat, Media, Call, WebSocket và dịch | `CHAT_SEND_TEST_DB_URL`, `CHAT_SEND_TEST_DB_USER`, `CHAT_SEND_TEST_DB_PASSWORD`. Thêm `MEDIA_TOOLS_TEST=true` để chạy ca dùng FFmpeg thật. |
| AI | `AI_TEST_DB_URL=jdbc:mysql://127.0.0.1:3306/chat_app?connectionTimeZone=UTC`, `AI_TEST_DB_USER`, `AI_TEST_DB_PASSWORD`. Dùng tiến trình MySQL riêng trên máy thử vì tên schema trùng với tên mặc định. Bật `AI_TEST_BENCHMARK=true` để chạy thêm benchmark. Bộ test dùng provider cục bộ, không cần khóa thật. |
| DIRECT cũ | `DIRECT_CHAT_TEST_DB_URL`, `DIRECT_CHAT_TEST_DB_USER`, `DIRECT_CHAT_TEST_DB_PASSWORD` với schema riêng. |
| Nhóm và bạn bè | `GROUP_TEST_PORT`, `GROUP_TEST_USER`, `GROUP_TEST_PASSWORD` với `chat_group_test` trên 127.0.0.1. |
| OTP và phiên | Chạy riêng `mvn -Dtest=OtpFlowIT test` và `mvn -Dtest=SessionLifecycleIT test`. Mỗi lần dùng schema trống riêng với `OTP_IT_URL=jdbc:mysql://127.0.0.1:3306/otp_it_1?connectionTimeZone=UTC`, thay số cuối tên schema cho lượt sau. Dùng `DB_USER` và `DB_PASSWORD` của MySQL thử nghiệm. |
| Tải demo | Chạy riêng `mvn -Dtest=BackendDemoLoadIT test` với `CHAT_LOAD_TEST_DB_URL=jdbc:mysql://127.0.0.1:3306/chat_load_test?connectionTimeZone=UTC`. Cần schema thử nghiệm mới, trống, và `DB_USER`, `DB_PASSWORD` của MySQL thử nghiệm. |

Đặt `OTP_SMTP_HOST=false`, để trống `FCM_SERVICE_ACCOUNT` và `TRANSLATION_URL` khi chạy bộ test cục bộ. Các ca mô phỏng không kiểm chứng khả năng giao thư, giao push hay kết nối TURN ngoài mạng.

## Vận hành

Log HTTP ghi mẫu đường dẫn, trạng thái, thời gian xử lý tính bằng micro giây và mã tương quan `X-Request-Id`. Dùng mẫu đường dẫn để tổng hợp p95, tỷ lệ 4xx, 5xx và 429 theo khoảng thời gian. Server ghi định kỳ số kết nối WebSocket, độ dài hàng đợi OTP khi bật SMTP và ghi trạng thái khi kết thúc cuộc gọi.

`BackendDemoLoadIT` tạo 500 người dùng, mỗi người một phiên và một WebSocket, chia vào hai nhóm, mỗi nhóm 30 tin văn bản. Sau 30 lượt đọc làm nóng, test lên lịch 50 lượt đọc mỗi giây trong 30 giây, xen kẽ danh sách hội thoại với lịch sử 30 tin. Các dòng `DEMO` ghi số kết nối còn mở, số lượt đọc, số lỗi server và p95 đo phía client qua HTTP loopback. Cần đo riêng HTTPS qua mạng, dữ liệu lớn, upload, số liệu JVM, Hikari, I/O và các dịch vụ ngoài trên máy triển khai.

Lên lịch sao lưu hằng ngày cho cả MySQL và volume `uploads`. Tạm dừng ghi và các job nền trong lúc chụp bản sao nhất quán. Xuất dữ liệu với `mysqldump --single-transaction --triggers --routines --events`, lưu cùng bản sao kho tệp có cùng mốc thời gian. Mã hóa và giới hạn quyền truy cập bản sao. Lưu khóa và cấu hình bí mật riêng.

Để khôi phục, tạo MySQL và volume mới tách biệt, nạp bản dump có trigger, khôi phục tệp theo đúng storage key và cấp quyền cho tài khoản chạy backend. Khởi động với cấu hình phù hợp, kiểm tra health, đăng nhập, đọc lịch sử và tải một số tệp mẫu bằng Bearer trước khi chuyển lưu lượng. Giữ bản cũ cho đến khi xác nhận khôi phục thành công.
