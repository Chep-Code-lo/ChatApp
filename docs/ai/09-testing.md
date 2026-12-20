# Kiểm thử và tái lập

## Chuẩn bị

JDK 21, Maven 3.9.11, Android SDK 37, thiết bị thử API 36 trở lên, Docker và MySQL 8.4. Không dùng cơ sở dữ liệu chung. Các kiểm thử MySQL tạo người dùng, hội thoại và nhiều tin tổng hợp, không chạy được với tài khoản chỉ đọc. Dùng schema trống tách biệt cho mỗi bộ yêu cầu trạng thái ban đầu sạch. Không nhập lại schema vào dữ liệu đã có. Không cần khóa LLM thật.

Maven trong lần kiểm tra này chạy ở bản sao chỉ chứa backend/pom.xml, backend/src và database/schema.sql để không thay đổi ba tệp đã được theo dõi dưới target. Khi tái lập, chạy lệnh từ gốc nếu chưa chuyển thư mục. Ví dụ sau dùng mật khẩu thử ngẫu nhiên trong tiến trình PowerShell, container tạm nghe trên loopback.

```powershell
$env:MYSQL_ROOT_PASSWORD = [guid]::NewGuid().ToString('N')
docker run --name nexa-ai-check -d -p 127.0.0.1:33941:3306 -e MYSQL_ROOT_PASSWORD -e MYSQL_ROOT_HOST=% mysql:8.4 --ngram-token-size=2
# Chờ MySQL sẵn sàng trước khi nạp dữ liệu
docker cp database/schema.sql nexa-ai-check:/tmp/nexa.sql
docker exec nexa-ai-check sh -ec 'MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --default-character-set=utf8mb4 -uroot < /tmp/nexa.sql'
$env:AI_TEST_DB_URL='jdbc:mysql://127.0.0.1:33941/chat_app?connectionTimeZone=UTC&rewriteBatchedStatements=true'
$env:AI_TEST_DB_USER='root'
$env:AI_TEST_DB_PASSWORD=$env:MYSQL_ROOT_PASSWORD
Set-Location backend
mvn -B -ntp clean verify
mvn -B -ntp '-Dtest=AiServiceTest,OpenAiCompatibleProviderTest,ChatSearchTest,AiContextMySqlTest,AiWorkflowMySqlTest' test
```

## Phạm vi

| Nhóm | Đã kiểm tra |
|---|---|
| OpenAiCompatibleProviderTest | Hai định dạng API, đường dẫn, khóa trống, JSON, TEXT, timeout kể cả lúc nhận body, 4xx/5xx, lỗi cấu hình, 404 dự phòng, TTL, giới hạn, cache, ngắt mạch, gộp yêu cầu và kiểm tra quyền khi phải chờ |
| AiServiceTest | 10 chế độ nháp, nhãn riêng tư, lọc nội dung, giới hạn ngữ cảnh, ID và deadline sai, đích dịch, gợi ý trùng, lừa đảo, ngoại lệ quyền trên cache và điều kiện dự phòng |
| AiContextMySqlTest và ChatSearchTest | Quyền theo nhóm và 1–1, thành viên rời nhóm, chặn hai chiều, sai phòng, rút đồng ý, phạm vi ngày, mốc chưa đọc, truy vấn tiếng Việt và tiếng Anh |
| AiWorkflowMySqlTest | Spring Boot chạy cổng ngẫu nhiên trên 127.0.0.1, bearer thật của tài khoản thử, MySQL, máy chủ LLM loopback. Kiểm tra cả 6 tác vụ, ID không hợp lệ, quyền, cache, markRead, loại thành viên ngay khi provider đang chạy |
| ChatAiStateTest và ChatAiFlowTest | Nháp, hủy, áp dụng, lỗi timeout, thu hồi tùy chọn, trả lời, xoay, nhận mốc, nguồn, hỏi từ một tin, dịch và cảnh báo trên UI. Dữ liệu chặn tại interceptor, không gửi ra mạng công cộng |

Trong bộ hồi quy cũ, CHAT_SEND_TEST_DB_URL, DIRECT_CHAT_TEST_DB_URL và cặp biến tương ứng với hậu tố USER / PASSWORD phải chỉ vào các schema thử cùng cấu trúc nhưng riêng biệt. GROUP_TEST_PORT, GROUP_TEST_USER và GROUP_TEST_PASSWORD dùng schema `chat_group_test`. Tạo các schema này từ bản sao schema.sql chỉ thay tên DB trong hai câu lệnh đầu. Đặt MEDIA_TOOLS_TEST=true khi ffmpeg và ffprobe có trong PATH. Dùng SESSION_JWT_KEY, OTP_HMAC_KEY ngẫu nhiên cho tiến trình thử, để trống FCM_SERVICE_ACCOUNT và TRANSLATION_URL, tắt SMTP thật. OtpFlowIT tự thu OTP trong RAM. Hai kiểm thử sau cần hai database mới độc lập vì SessionLifecycleIT yêu cầu bảng users rỗng.

```powershell
# Trong backend, DB_USER và DB_PASSWORD là tài khoản thử của schema mới
$env:OTP_IT_URL='jdbc:mysql://127.0.0.1:33941/otp_it_162?connectionTimeZone=UTC'
mvn -B -ntp '-Dtest=OtpFlowIT' test
$env:OTP_IT_URL='jdbc:mysql://127.0.0.1:33941/otp_it_163?connectionTimeZone=UTC'
mvn -B -ntp '-Dtest=SessionLifecycleIT' test
```

Lần đầu dùng chung một schema, OtpFlowIT đạt nhưng SessionLifecycleIT dừng vì đã có một tài khoản. Khi chạy riêng trên schema mới cả hai đạt. Đây là yêu cầu của fixture. Không dọn bảng người dùng để chạy test.

## Android

Dùng máy ảo riêng, không đăng nhập tài khoản thật. Dự án cần google-services.json hiện có. Các test UI thư viện, popup và hộp thoại cần thiết bị thử có animation tắt để tránh kiểm tra trước khi cửa sổ hoàn tất hiển thị. Bản chạy kiểm tra dùng AVD Medium_Phone_API_37.0 ở chế độ read-only.

```powershell
# Từ gốc dự án
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:testDebugUnitTest :app:lintDebug
.\gradlew.bat :app:connectedDebugAndroidTest
.\gradlew.bat :app:connectedDebugAndroidTest '-Pandroid.testInstrumentationRunnerArguments.class=com.example.chatapp.chat.ChatAiFlowTest'
```

Sáu lỗi giao diện ban đầu tái hiện trên APK gốc 16dfcdd. Fixture cũ chưa mô phỏng lịch sử cuộc gọi, thông báo và giao diện chuông mới. Sau khi cập nhật, bộ đầy đủ còn phát hiện yêu cầu đồng bộ cuộc gọi lúc mở inbox và bước chào mừng trước đăng nhập. Test giữ các điều kiện về xác thực, quyền, nút chấp nhận/từ chối và vòng đời cuộc gọi. Xem [báo cáo cuối](13-final-report.md) cho trạng thái cuối cùng.

## Benchmark

Đo bằng dữ liệu giả lập, không cần Internet hay model tính phí. Xem [MySQL](10-performance-report.md), [provider](10b-provider-performance.md) và [kiến trúc](02-architecture.md). Đặt AI_HTTP_BENCHMARK=true khi chạy riêng AiWorkflowMySqlTest để thêm 36 lần gọi tóm tắt trúng cache qua HTTP với xác thực và kiểm tra lại quyền. Không bật cờ hiệu năng cho bộ mặc định.
