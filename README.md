<p align="center">
  <img src="mobile/app/src/main/res/drawable-nodpi/auth_qall_logo.png" width="104" alt="Logo QALL">
</p>

# QALL · ChatApp

**QALL là ứng dụng Android cho phép nhắn tin, chia sẻ tệp, gọi thoại và gọi video theo thời gian thực.** Kho mã ChatApp chứa ứng dụng Android, máy chủ Spring Boot và bộ lệnh SQL để khởi tạo MySQL.

[Kiến trúc](#kien-truc) · [Luồng gửi tin](#gui-tin) · [Bản đồ mã nguồn](#ma-nguon) · [Chạy thử](#chay-thu) · [Tích hợp](#tich-hop) · [Kiểm thử](#kiem-thu) · [Vận hành](#van-hanh)

| Tính năng | Người dùng có thể làm gì? |
| --- | --- |
| Quản lý tài khoản | Đăng ký bằng OTP qua email, đăng nhập, khôi phục mật khẩu, đổi ảnh đại diện và ảnh bìa. |
| Kết nối với mọi người | Tìm bạn theo số điện thoại, gửi và duyệt lời mời, chặn liên hệ, tạo nhóm, mời bằng liên kết và phân quyền thành viên. |
| Trò chuyện riêng hoặc theo nhóm | Gửi văn bản, ảnh, video, tệp và ghi âm. Trả lời, chuyển tiếp, thả cảm xúc, tìm tin cũ và xem kho tệp của hội thoại. |
| Gọi điện | Gọi thoại hoặc video 1–1, gọi nhóm tối đa **6 người** và xem lịch sử cuộc gọi trong hội thoại. |
| Dịch và trợ lý AI | Dịch từng tin theo yêu cầu. Khi bật AI, người dùng có thể chỉnh bản nháp, nhận gợi ý trả lời, tóm tắt hội thoại, hỏi về tin cũ và kiểm tra dấu hiệu lừa đảo. |

<a id="kien-truc"></a>

## Kiến trúc hệ thống

```mermaid
flowchart LR
    A["Android · QALL"] <-->|"REST + WebSocket"| B["Spring Boot"]
    A <-->|"WebRTC"| P["Thiết bị khác"]
    B --> D[("MySQL 8.4")]
    B --> U["Kho tệp uploads"]
    B --> S["SMTP · Email OTP"]
    B --> F["Firebase · Push"]
    B --> T["LibreTranslate"]
    B --> I["Dịch vụ AI"]
    classDef client fill:#e3f5df,stroke:#478044,color:#18391b
    classDef server fill:#dfedff,stroke:#37699b,color:#163556
    classDef external fill:#f5f5f5,stroke:#888,color:#333,stroke-dasharray:4 3
    class A,P client
    class B,D,U server
    class S,F,T,I external
```

Các ô xanh lá là thiết bị người dùng. Các ô xanh dương là thành phần chạy bằng Docker Compose. Các ô nét đứt là dịch vụ cần cấu hình riêng.

| Thành phần | Vai trò |
| --- | --- |
| **REST** · `/api/v1` | Android gửi yêu cầu đăng nhập, đọc lịch sử, gửi tin, tải tệp và quản lý cuộc gọi. |
| **WebSocket** · `/ws` | Máy chủ báo tin mới, thay đổi hội thoại và sự kiện cuộc gọi cho các phiên đang kết nối. |
| **WebRTC** | Các thiết bị truyền âm thanh và hình ảnh. Backend điều phối cuộc gọi và cấp cấu hình ICE. TURN có thể chuyển tiếp luồng khi hai máy không kết nối trực tiếp được. |
| **Lưu trữ** | MySQL lưu tài khoản, hội thoại, tin nhắn và thông tin tệp. Nội dung tệp và ảnh thu nhỏ nằm trong `uploads`. |

Android gửi `Authorization: Bearer <accessToken>` khi gọi API yêu cầu đăng nhập và khi bắt tay WebSocket. Khi triển khai, dùng **HTTPS** cho REST và **WSS** cho WebSocket. Backend còn hỗ trợ các đường dẫn cũ dưới `/api/v1/direct-chat`, gồm cả socket `/api/v1/direct-chat/events`.

<a id="gui-tin"></a>

## Một tin nhắn đi từ máy A đến máy B thế nào?

```mermaid
sequenceDiagram
    participant A as Android A
    participant S as Spring Boot
    participant D as MySQL
    participant B as Android B
    opt Tin có tệp đính kèm
        A->>S: POST /files
        S-->>A: Trả về mã tệp
    end
    A->>S: POST /conversations/{id}/messages
    S->>D: Kiểm tra thành viên và clientMessageId
    alt Tin mới hợp lệ
        S->>D: Lưu tin và cập nhật hội thoại
        D-->>S: Xác nhận giao dịch
        S-->>B: WebSocket · message.created
        S-->>A: HTTP 201 · Tin đã lưu
    else Gửi lại cùng mã và nội dung
        S-->>A: HTTP 200 · Trả lại tin đã lưu
    end
```

Các đường dẫn REST trong sơ đồ đã lược bỏ `/api/v1`. Khi mạng chập chờn, ứng dụng có thể gửi lại cùng `clientMessageId`. Khóa duy nhất theo **người gửi và mã tin phía máy khách** giúp tránh tạo hai bản ghi. Máy chủ chỉ phát sự kiện sau khi giao dịch thành công.

**Đọc theo luồng xử lý** · [ChatData.java](mobile/app/src/main/java/com/example/chatapp/chat/ChatData.java) → [ChatMessageController.java](backend/src/main/java/com/example/chatapp/chat/controller/ChatMessageController.java) → [MessageSendService.java](backend/src/main/java/com/example/chatapp/chat/service/MessageSendService.java) → [SocketRegistry.java](backend/src/main/java/com/example/chatapp/realtime/SocketRegistry.java)

<details>
<summary><strong>Xem quan hệ giữa các bảng dữ liệu chính</strong></summary>

```mermaid
erDiagram
    users ||--o{ conversation_members : "tham gia"
    conversations ||--o{ conversation_members : "gồm"
    conversation_members ||--o{ messages : "gửi"
    messages ||--o{ message_attachments : "đính kèm"
    files ||--o{ message_attachments : "được dùng trong"
    messages ||--o{ message_reactions : "nhận"
    messages ||--o{ message_translations : "có bản dịch"
    conversations ||--o{ call_rooms : "mở phòng"
    call_rooms ||--o{ call_room_members : "gồm"
```

- `conversations.type` phân biệt `DIRECT` và `GROUP`. Mỗi dòng `conversation_members` lưu vai trò, mốc đã đọc và số tin chưa đọc của một người trong hội thoại.
- `auth_sessions`, `user_devices` và `otp_challenges` quản lý phiên, thiết bị và xác minh. `ai_user_preferences` lưu lựa chọn riêng tư của từng người.
- `calls` và `active_calls` phục vụ thoại 1–1. Video 1–1 và cuộc gọi nhóm dùng `call_rooms` và `call_room_members`.

Xem [schema đầy đủ](database/schema.sql) để tra cột, chỉ mục, khóa ngoại và trigger.

</details>

<a id="ma-nguon"></a>

## Bản đồ mã nguồn

| Phần dự án | Công nghệ | Điểm bắt đầu |
| --- | --- | --- |
| [Android](mobile/app) | Java, XML, Material, OkHttp, WebRTC, Firebase Messaging | [MainActivity](mobile/app/src/main/java/com/example/chatapp/MainActivity.java) · [Giao diện](mobile/app/src/main/res/layout) · [Cấu hình build](mobile/app/build.gradle.kts) |
| [Backend](backend) | Java 21, Spring Boot 4.0.9, Spring Security, JPA, JDBC, Maven | [ChatAppApplication](backend/src/main/java/com/example/chatapp/ChatAppApplication.java) · [Cấu hình](backend/src/main/resources/application.properties) · [Dependencies](backend/pom.xml) |
| [Dữ liệu](database) | MySQL 8.4, SQL | [Khởi tạo](database/schema.sql) · [Nâng cấp](database/migrations) |
| Môi trường chạy | Docker Compose, FFmpeg, ffprobe | [Compose](docker-compose.yml) · [Dockerfile](backend/Dockerfile) · [Biến môi trường](.env.example) |

**Tìm mã theo tính năng**

| Tính năng | Android | Backend |
| --- | --- | --- |
| Đăng nhập, phiên, hồ sơ | [auth](mobile/app/src/main/java/com/example/chatapp/auth) · [core/storage](mobile/app/src/main/java/com/example/chatapp/core/storage) | [auth](backend/src/main/java/com/example/chatapp/auth) · [user](backend/src/main/java/com/example/chatapp/user) · [security](backend/src/main/java/com/example/chatapp/common/security) |
| Bạn bè và nhóm | [group](mobile/app/src/main/java/com/example/chatapp/group) | [GroupController](backend/src/main/java/com/example/chatapp/group/GroupController.java) |
| Hội thoại và tin nhắn | [chat](mobile/app/src/main/java/com/example/chatapp/chat) · [ChatOutbox](mobile/app/src/main/java/com/example/chatapp/chat/ChatOutbox.java) | [chat](backend/src/main/java/com/example/chatapp/chat) · [realtime](backend/src/main/java/com/example/chatapp/realtime) |
| Tệp và ghi âm | [media](mobile/app/src/main/java/com/example/chatapp/media) · [ChatVoiceComposer](mobile/app/src/main/java/com/example/chatapp/chat/ChatVoiceComposer.java) | [media](backend/src/main/java/com/example/chatapp/media) |
| Cuộc gọi và thông báo | [RoomController](mobile/app/src/main/java/com/example/chatapp/chat/RoomController.java) · [core/push](mobile/app/src/main/java/com/example/chatapp/core/push) | [call](backend/src/main/java/com/example/chatapp/call) · [FcmClient](backend/src/main/java/com/example/chatapp/common/push/FcmClient.java) |
| AI và dịch | [ChatAi](mobile/app/src/main/java/com/example/chatapp/chat/ChatAi.java) · [ChatTranslation](mobile/app/src/main/java/com/example/chatapp/chat/ChatTranslation.java) | [ai](backend/src/main/java/com/example/chatapp/ai) · [translation](backend/src/main/java/com/example/chatapp/translation) |

<a id="chay-thu"></a>

## Chạy thử từ máy mới

Các lệnh dưới đây dùng **PowerShell tại thư mục gốc**. Để chạy máy chủ, cần Docker có Compose v2. Để thử trên điện thoại, cần thêm Android Studio, Android SDK và một địa chỉ HTTPS mà thiết bị truy cập được.

### 1. Chuẩn bị cấu hình

```powershell
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
```

Mở `.env` và điền các giá trị sau. Nếu đã có cấu hình, chỉ bổ sung biến còn thiếu.

| Biến | Cách đặt |
| --- | --- |
| `DB_NAME`, `DB_USER` | Giữ `chat_app` và `chatapp` cho lần khởi tạo mặc định. Tên `chat_app` được ghi trực tiếp trong SQL. |
| `MYSQL_ROOT_PASSWORD`, `DB_PASSWORD` | Đặt hai mật khẩu khác nhau cho tài khoản quản trị MySQL và tài khoản ứng dụng. |
| `SESSION_JWT_KEY`, `OTP_HMAC_KEY` | Dùng hai khóa Base64 khác nhau, mỗi khóa từ ít nhất 32 byte ngẫu nhiên. Giữ ổn định qua các lần khởi động. |
| `OTP_SMTP_HOST`, `OTP_SMTP_PORT`, `OTP_SMTP_USERNAME`, `OTP_SMTP_PASSWORD`, `OTP_SMTP_FROM` | Cấu hình SMTP hỗ trợ STARTTLS để đăng ký và đặt lại mật khẩu. Mặc định `OTP_SMTP_HOST=false` tắt gửi mail, các thao tác cần gửi OTP có thể trả HTTP 503. |

Tạo hai khóa bằng PowerShell. Sao chép mỗi dòng kết quả vào một biến khóa trong `.env`.

```powershell
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
$bytes = New-Object byte[] 32
1..2 | ForEach-Object {
    $rng.GetBytes($bytes)
    [Convert]::ToBase64String($bytes)
}
$rng.Dispose()
```

> **Bảo mật** · Giữ `.env`, khóa AI và tài khoản dịch vụ Firebase ở máy chủ. Không đưa các bí mật này vào Git hoặc APK.

### 2. Khởi động MySQL và backend

```powershell
docker compose --profile backend config --quiet
docker compose --profile backend up --build -d
docker compose --profile backend ps
docker compose logs --tail=100 backend
```

Đợi cả `mysql` và `backend` chuyển sang **healthy**. Mặc định Compose chỉ mở `127.0.0.1:3306` và `127.0.0.1:8080` trên máy chủ. Backend tự kiểm tra kết nối MySQL và quyền ghi thư mục tệp qua `GET /internal/health` bên trong container.

> **Nếu đã có dữ liệu**, xem [hướng dẫn nâng cấp](#van-hanh) trước khi đổi phiên bản. Compose chỉ nạp `schema.sql` khi khởi tạo volume MySQL mới. Hibernate kiểm tra schema với `validate` và Flyway đang tắt.

<details>
<summary><strong>Chạy backend trực tiếp bằng Maven thay cho container</strong></summary>

Cài JDK 21, Maven, FFmpeg và ffprobe trong `PATH`. Có thể khởi động riêng MySQL bằng `docker compose up -d mysql`. Nếu tự quản lý MySQL 8.4, hãy nạp [schema](database/schema.sql) vào máy chủ mới và cấp quyền cho tài khoản ứng dụng.

Truyền `DB_USER`, `DB_PASSWORD`, hai khóa và cấu hình dịch vụ vào môi trường Java hoặc IDE. Maven không tự nạp `.env` của Compose. Đặt `DB_URL` nếu khác `jdbc:mysql://localhost:3306/chat_app?connectionTimeZone=UTC`. Đảm bảo Java có quyền đọc, ghi `UPLOAD_DIR` (mặc định `./uploads`).

```powershell
Set-Location backend
mvn -B -ntp verify
java -jar target/chatapp-backend-0.0.1-SNAPSHOT.jar
```

</details>

### 3. Kết nối ứng dụng Android

Mở **thư mục gốc ChatApp** trong Android Studio. [settings.gradle.kts](settings.gradle.kts) ánh xạ module `:app` tới `mobile/app`. Cài SDK 37 và dùng máy thật hoặc giả lập từ **Android 13 (API 33)**. Gradle Wrapper dùng Gradle 9.6.0, [Gradle Daemon yêu cầu JDK 25](gradle/gradle-daemon-jvm.properties). Kiểm tra `org.gradle.java.home` trong [gradle.properties](gradle.properties) nếu đường dẫn Android Studio trên máy khác với cấu hình có sẵn.

**Bản Android hiện trỏ tới `https://api.hackerlo.online`.** Khởi động Compose trên máy cá nhân không tự đổi địa chỉ này. Để thử với backend vừa chạy, thực hiện lần lượt các bước sau.

1. Dùng reverse proxy có chứng chỉ HTTPS được Android tin cậy. Chuyển tiếp `/api/v1/*` và WebSocket Upgrade tại `/ws` tới `127.0.0.1:8080`, giữ header `Authorization` và chặn `/internal/*`. [ChatData](mobile/app/src/main/java/com/example/chatapp/chat/ChatData.java) yêu cầu HTTPS.
2. Đặt `BACKEND_ORIGIN` trong [Constants.java](mobile/app/src/main/java/com/example/chatapp/core/utils/Constants.java) thành địa chỉ mới, ví dụ `https://chat.example.org`, không kèm `/api/v1`.
3. Đồng bộ Gradle, chọn thiết bị rồi bấm **Run** hoặc dùng lệnh sau khi đã kết nối một thiết bị qua ADB.

```powershell
.\gradlew.bat :app:installDebug
```

Chỉ cần tạo APK thì chạy `.\gradlew.bat :app:assembleDebug`. Tệp kết quả nằm ở `mobile/app/build/outputs/apk/debug/app-debug.apk`.

### Chính sách vận hành và nâng cấp

- **MySQL hiện có** cần chạy [20261222_ai_daily_usage.sql](database/migrations/20261222_ai_daily_usage.sql) trên đúng schema trước khi triển khai backend. Script tạo bảng mới và có thể chạy lại. Bản cài mới đã có bảng trong `database/schema.sql`. Giữ bảng nếu quay lại bản backend cũ.
- **AI** dùng ngày UTC và khóa bộ đếm toàn hệ thống trước bộ đếm cá nhân trong cùng giao dịch. `AI_GLOBAL_DAILY_TOKEN_BUDGET` mặc định 3.000.000 token/ngày, `AI_DAILY_TOKEN_BUDGET` mặc định 300.000 mỗi người. Trừ trước chi phí ước tính, đối soát theo số token nhà cung cấp trả về. Khi nhà cung cấp từ chối rõ ràng yêu cầu và không còn lần thử với mô hình dự phòng, hệ thống hoàn token cho cả hai hạn mức và vẫn tính lượt gọi. Khi không rõ kết quả, giữ số đã đặt trước. Hạn mức token không thay thế giới hạn tiền trên tài khoản nhà cung cấp.
- **Tệp** có hạn mức `STORAGE_PER_USER=1GB` tính cả tệp chờ và tệp đã gắn theo dung lượng bản gốc. `STORAGE_MIN_FREE=2GB` giữ khoảng trống trên ổ lưu tệp. Hệ thống từ chối tải thêm khi quá hạn mức, giữ nguyên dữ liệu cũ. Tệp chờ quá 24 giờ được dọn theo giờ. Khi gỡ hoặc thay ảnh đại diện, ảnh bìa hay ảnh nhóm, hệ thống chỉ xóa ảnh gốc và ảnh thu nhỏ sau khi giao dịch thành công và không còn hồ sơ, nhóm hoặc tin nhắn nào tham chiếu. Tác vụ theo giờ cũng dọn ảnh cũ đã mất mọi tham chiếu. Ảnh đại diện và ảnh bìa cá nhân bị ẩn khi một trong hai bên đã chặn bên kia. Tệp chia sẻ trong hội thoại vẫn theo quyền thành viên.
- **Nhóm** có tối đa 256 người tính cả chủ nhóm. Chủ nhóm cần chuyển quyền hoặc đóng nhóm trước khi vô hiệu hóa tài khoản. Thành viên vô hiệu hóa tài khoản sẽ rời các nhóm đang hoạt động và các liên kết mời họ đã tạo bị thu hồi. Lịch sử tin nhắn vẫn được giữ.
- **Đăng nhập** giới hạn 10 lần sai trong 15 phút cho mỗi số điện thoại đã chuẩn hóa, 5 lần sai cho mỗi cặp số điện thoại và IP. Đăng nhập đúng xóa số lần sai của tài khoản. Bộ đếm đăng nhập nằm trong tiến trình. Cả hai WebSocket giới hạn 40 khung văn bản/giây/kết nối. API nhắn tin trực tiếp cũ chuyển yêu cầu văn bản sang cùng dịch vụ gửi tin với API mới và giữ định dạng phản hồi cũ.
- **Reverse proxy** dùng `SERVER_FORWARD_HEADERS_STRATEGY=native` trong Compose. Đặt `TRUSTED_PROXY_REGEX` khớp chính xác địa chỉ proxy mà Tomcat nhìn thấy. Với Docker, xem gateway bằng `docker inspect --format '{{range .NetworkSettings.Networks}}{{println .Gateway}}{{end}}' chatapp-backend-1`. Nếu Caddy trên máy chủ đi qua gateway `172.18.0.1`, ví dụ dùng `127[.]0[.]0[.]1|::1|172[.]18[.]0[.]1`. Kiểm tra lại khi tạo mạng mới. Không tin cậy toàn bộ dải mạng nội bộ. Với Caddy nhận kết nối trực tiếp, dùng cấu hình dưới đây. Nếu có CDN, chỉ chuyển IP từ header do CDN cấp khi địa chỉ kết nối thuộc dải CDN đã xác minh. Giữ quy tắc Cloudflare hiện có trên Oracle.

```caddyfile
@chat path /api/v1/* /ws
reverse_proxy @chat 127.0.0.1:8080 {
    header_up -Forwarded
    header_up X-Forwarded-For {remote_host}
    header_up X-Real-IP {remote_host}
}
```

- **Firebase Android** dùng tệp riêng `mobile/app/google-services.local.json` tải từ dự án Firebase. Gradle cũng nhận tên chuẩn `google-services.json`. Cả hai được bỏ qua trong Git. Khi thiếu tệp, ứng dụng vẫn build và bỏ qua đăng ký push. Trước khi phát hành, vào Google Cloud Console → APIs & Services → Credentials, chọn khóa Android tương ứng, giới hạn theo ứng dụng Android `com.example.chatapp` và SHA-1 của từng chứng chỉ ký hợp lệ. Dùng `gradlew.bat :app:signingReport` cho bản cục bộ, lấy chứng chỉ ký ứng dụng trên Play Console nếu dùng Play App Signing. Kiểm tra Firebase sau khi áp dụng. Xóa tệp khỏi bản mới không xóa lịch sử Git hoặc thay đổi giới hạn trên Cloud.
- **CI** trong [ci.yml](.github/workflows/ci.yml) chạy kiểm thử backend với MySQL riêng, kiểm thử Android và build APK khi có pull request hoặc khi đẩy lên main. Không dùng tài khoản dịch vụ thật hay tự triển khai.

### 4. Kiểm tra bằng hai tài khoản

- Tên hiển thị và tên nhóm giới hạn 100 điểm mã Unicode. Khi vô hiệu hóa, người dùng phải chuyển quyền các nhóm đang sở hữu hoặc rời nhóm chỉ còn mình để đóng nhóm. Máy chủ thu hồi mọi phiên, xóa tiểu sử và gỡ liên kết ảnh hồ sơ, vẫn giữ bản ghi tài khoản và lịch sử tin nhắn.
- Tab Nhóm gọi `GET /api/v1/conversations?type=GROUP&limit=50`. Con trỏ chỉ dùng lại với cùng bộ lọc. Khi mở hội thoại, kết nối lại hoặc thay đổi thành viên, ứng dụng tải thông tin thành viên. Các lần đồng bộ tin khác chỉ cần trang lịch sử đã kiểm tra quyền.
- Gửi lại tin cá nhân phải còn quyền liên lạc và khớp nội dung, loại, tin được trả lời và trạng thái chuyển tiếp. Chỉ tải lại tệp ghi âm khi máy chủ báo `VOICE_UPLOAD_MISSING`. Nếu chưa rõ kết quả, giữ cả mã tệp và mã tin khi thử lại.

| Thao tác | Kết quả cần thấy |
| --- | --- |
| Đăng ký A và B bằng email nhận được OTP, đăng nhập trên hai thiết bị rồi kết bạn. | Hai bên thấy nhau trong danh sách bạn bè. |
| A gửi văn bản và ảnh cho B khi B đang mở hội thoại. | B nhận tin mà không cần tải lại. Mở lại hội thoại vẫn thấy tin và ảnh. |
| B trả lời tin của A và thả cảm xúc. | A thấy trích dẫn và cảm xúc trên đúng tin. |
| Khi đã cấu hình ICE, thử gọi video rồi kết thúc. | Hai máy trao đổi hình và tiếng. Cuộc gọi đã kết thúc xuất hiện trong lịch sử. |

<a id="tich-hop"></a>

## Dịch vụ tích hợp

Compose chạy MySQL và backend. Các dịch vụ dưới đây cần cấu hình riêng trong `.env` theo [tệp mẫu](.env.example). Sau khi đổi biến, chạy `docker compose --profile backend up -d --no-deps backend` khi MySQL đang hoạt động.

| Dịch vụ | Cấu hình và cách kiểm tra |
| --- | --- |
| **WebRTC** | Đặt `STUN_URL`. Để hỗ trợ kết nối qua TURN, thêm `TURN_URL` và `TURN_SECRET`. `GET /api/v1/webrtc/ice-servers` cấp thông tin kết nối tạm thời và trả 503 nếu thiếu máy chủ ICE hợp lệ. |
| **Firebase Cloud Messaging** | Đặt tệp tài khoản dịch vụ tại `backend/.secrets/firebase.json` và `FCM_SERVICE_ACCOUNT=/run/chatapp/firebase.json` trong Compose. Khi chạy Java trực tiếp, dùng đường dẫn trên máy. Android cần `google-services.json` cùng dự án Firebase và quyền thông báo. Để trống biến backend sẽ tắt push. |
| **LibreTranslate** | Đặt `TRANSLATION_URL` là URL POST đầy đủ, thêm `TRANSLATION_API_KEY` nếu cần. Chỉ dùng dịch vụ được phép xử lý nội dung chat. Khi chưa cấu hình, vẫn đọc được bản dịch đã lưu, yêu cầu dịch mới trả 503. |
| **AI** | Mặc định `AI_ENABLED=false`. Đặt `AI_BASE_URL`, `AI_API_KEY`, `AI_MODEL`, chọn `AI_API_MODE=CHAT_COMPLETIONS` hoặc `RESPONSES`, rồi bật `AI_ENABLED=true`. Dịch tin nhắn có cấu hình độc lập. |

#### Phục hồi thông báo và xóa tệp

- Android đọc `mobile/app/google-services.local.json` hoặc `google-services.json`. Backend dùng Google Auth để cấp và làm mới access token. Xem [.env.example](.env.example) để đặt timeout, số luồng, giới hạn hàng đợi và số lần gửi.
- Giữ nguyên volume `UPLOAD_DIR` khi khởi động lại. Mỗi thư mục `.push` chỉ có một tiến trình gửi. Tác vụ được ghi sau commit và chứa mã định danh cùng dấu vân tay của token cần thử lại. Mỗi lần thử đều truy vấn lại người nhận. Thông báo hết hạn sau 30 giây với cuộc gọi và 1 giờ với các loại khác.
- Nếu tiến trình dừng giữa lúc Firebase nhận yêu cầu và lúc xóa tác vụ, có thể gửi trùng. Nếu dừng sau commit nhưng trước khi ghi tác vụ, thông báo có thể bị mất. Android vẫn đồng bộ tin nhắn qua REST khi kết nối lại.
- Theo dõi log `Push pending` theo chu kỳ `FCM_METRICS_MS`. Khi hàng đợi xử lý đầy, tác vụ chờ trên đĩa. Nếu chạm `FCM_MAX_PENDING`, backend ghi nhận `rejected` và bỏ thông báo mới. Nếu đĩa lỗi, chỉ có thể thử lại trong bộ nhớ.
- Thư mục `.deletes` lưu danh sách tệp trước khi xóa bản ghi. Khi phục hồi, backend kiểm tra lại các ID trong MySQL và giữ tệp của những bản ghi còn tồn tại. Thư mục `.retry` lưu các lần xóa tệp tạm bị lỗi. Không xóa các thư mục này khi triển khai.

<details>
<summary><strong>AI · Quyền riêng tư và cách thử gợi ý trả lời</strong></summary>

1. Gọi `GET /api/v1/ai/settings` với Bearer token để xem cấu hình. Thử viết lại một bản nháp không chứa dữ liệu riêng tư để kiểm tra kết nối với nhà cung cấp.
2. Người yêu cầu bật AI. Tác giả phải cho phép chia sẻ nội dung của mình. Hai lựa chọn độc lập và mặc định đều tắt. [AiContextRepository](backend/src/main/java/com/example/chatapp/ai/repository/AiContextRepository.java) kiểm tra tư cách thành viên và quyền chia sẻ trước khi chọn ngữ cảnh.
3. Gửi một câu hỏi bằng văn bản, chọn **Gợi ý trả lời** rồi chọn một câu. Gợi ý nằm trong bản nháp tới khi người dùng bấm gửi.
4. Thử lại với ảnh, ghi âm, tin chuyển tiếp hoặc tin chưa được phép chia sẻ. Hệ thống không tự thay bằng một tin cũ hơn.

`POST /api/v1/conversations/{id}/ai/replies` yêu cầu `messageId` và có thể trả `AI_CONTEXT_EMPTY` khi tin đích không đủ điều kiện, `AI_CONSENT_REQUIRED` khi thiếu sự đồng ý hoặc `AI_ACCESS_DENIED` khi không được đọc nội dung. Tóm tắt theo ngày dùng giờ Việt Nam (UTC+7), từ 00:00 ngày đầu đến trước 00:00 ngày sau ngày cuối.

Khi lưu bằng `PUT /api/v1/ai/settings`, gửi `expectedRevision` bằng `revision` vừa đọc, dùng 0 nếu chưa có bản ghi. Khi nhận 409 `AI_SETTINGS_CHANGED`, tải lại cài đặt và chờ người dùng xác nhận. Các bản Android cũ thiếu trường này cần được cập nhật cùng backend.

Để tắt riêng gợi ý, đặt `AI_SMART_REPLY_ENABLED=false`. Để tắt toàn bộ AI, đặt `AI_ENABLED=false` rồi áp dụng lại cấu hình. Có thể giữ nguyên bảng tùy chọn.

</details>

<details>
<summary><strong>Cuộc gọi và thông báo · Các trường hợp cần thử trên thiết bị</strong></summary>

- Với cuộc gọi thoại trực tiếp, chỉ phiên khởi tạo được hủy khi đang đổ chuông. Sau khi nhận, chỉ phiên khởi tạo và phiên nhận được gác máy. Video cá nhân kiểm tra lại quan hệ bạn bè khi nhận lời mời. Hủy kết bạn không tự ngắt cuộc gọi đã kết nối.
- Thoại 1–1 dùng `/api/v1/calls`. Video 1–1 giữa bạn bè và cuộc gọi nhóm dùng `/api/v1/call-rooms`. Mỗi máy kết nối WebRTC tới từng người còn lại trong phòng.
- WebSocket chuyển các sự kiện `room.incoming`, `room.changed` và `room.signal`. Khi FCM được bật, [IncomingPush](backend/src/main/java/com/example/chatapp/call/service/IncomingPush.java) cũng gửi thông báo mời vào phòng và tắt chuông. Lời mời có hiệu lực 30 giây. Sau đó người chưa tham gia có trạng thái EXPIRED và không thể vào bằng cách nhận lời hoặc bắt đầu lại cuộc gọi đang diễn ra. Người đã tham gia vẫn tiếp tục cuộc gọi.
- Thử thêm người thứ ba, chuyển camera, tắt mic, từ chối, mất mạng và để người khởi tạo rời trước. Với phòng gọi, xoay màn hình giữ phiên, đưa ứng dụng xuống nền sẽ rời phòng và giải phóng camera, mic.
- `GET /api/v1/conversations/{id}/call-history` phân trang riêng cho cuộc gọi đã kết thúc, gồm cả thoại 1–1 cũ. Xem lịch sử không làm thay đổi trạng thái đọc tin.
- Chuông thông báo bạn bè dùng `GET /api/v1/friend-activity` với `view=all`, `received` hoặc `sent`. Chỉ người từ chối thấy thông báo từ chối. Máy lưu dấu đã xem riêng cho từng tài khoản.

</details>

<a id="kiem-thu"></a>

## Kiểm thử

Chạy từ thư mục gốc. Các bài kiểm thử tích hợp có thể bị bỏ qua khi thiếu biến môi trường. Kiểm tra cả số lượng `skipped` trong báo cáo.

| Phạm vi | Lệnh PowerShell | Điều kiện |
| --- | --- | --- |
| [Logic Android](mobile/app/src/test) | `.\gradlew.bat :app:testDebugUnitTest` | Chạy trên JVM |
| [Giao diện và tích hợp Android](mobile/app/src/androidTest) | `.\gradlew.bat :app:connectedDebugAndroidTest` | Máy thật hoặc giả lập API 33 trở lên |
| [Backend](backend/src/test) | `mvn -f backend/pom.xml -B -ntp verify` | JDK 21 và Maven |

Một số bài kiểm thử Android đối chiếu trực tiếp tên miền mặc định, ví dụ [LoginApiTest](mobile/app/src/androidTest/java/com/example/chatapp/auth/LoginApiTest.java). Kiểm tra các giá trị kỳ vọng này nếu đã đổi máy chủ.

<details>
<summary><strong>Biến môi trường cho kiểm thử MySQL và kiểm thử tải</strong></summary>

**Chỉ chạy trên dữ liệu thử nghiệm có thể xóa.** Dùng MySQL tách biệt, nạp bản sao của `schema.sql` và đổi tên trong cả `CREATE DATABASE` lẫn `USE` theo từng bộ kiểm thử. Chạy các lệnh Maven dưới đây từ thư mục `backend`.

| Bộ test | Cấu hình |
| --- | --- |
| Chat, Media, Call, WebSocket và dịch | `CHAT_SEND_TEST_DB_URL`, `CHAT_SEND_TEST_DB_USER`, `CHAT_SEND_TEST_DB_PASSWORD`. Thêm `MEDIA_TOOLS_TEST=true` để chạy ca dùng FFmpeg thật. |
| Danh sách nhóm và đồng bộ tin | Thêm `CHAT_DIRECTORY_BENCHMARK=true` cho `ConversationMySqlTest` trên MySQL thử nghiệm riêng. Ca đo tạo 999 hội thoại cá nhân và một nhóm, so sánh số lần gọi service cùng số byte JSON, sau đó đo phần lịch sử và thông tin thành viên trong nhóm 256 người. |
| AI | `AI_TEST_DB_URL=jdbc:mysql://127.0.0.1:3306/chat_app?connectionTimeZone=UTC`, `AI_TEST_DB_USER`, `AI_TEST_DB_PASSWORD`. Dùng tiến trình MySQL riêng trên máy thử vì tên schema trùng với tên mặc định. Bật `AI_TEST_BENCHMARK=true` để chạy thêm benchmark. Bộ test dùng provider cục bộ, không cần khóa thật. |
| DIRECT cũ | `DIRECT_CHAT_TEST_DB_URL`, `DIRECT_CHAT_TEST_DB_USER`, `DIRECT_CHAT_TEST_DB_PASSWORD` với schema riêng. |
| Nhóm và bạn bè | `GROUP_TEST_PORT`, `GROUP_TEST_USER`, `GROUP_TEST_PASSWORD` với `chat_group_test` trên 127.0.0.1. |
| OTP và phiên | Chạy riêng `mvn -Dtest=OtpFlowIT test` và `mvn -Dtest=SessionLifecycleIT test`. Mỗi lần dùng schema trống riêng với `OTP_IT_URL=jdbc:mysql://127.0.0.1:3306/otp_it_1?connectionTimeZone=UTC`, thay số cuối tên schema cho lượt sau. Dùng `DB_USER` và `DB_PASSWORD` của MySQL thử nghiệm. |
| Tải demo | Chạy riêng `mvn -Dtest=BackendDemoLoadIT test` với `CHAT_LOAD_TEST_DB_URL=jdbc:mysql://127.0.0.1:3306/chat_load_test?connectionTimeZone=UTC`. Cần schema thử nghiệm mới, trống, và `DB_USER`, `DB_PASSWORD` của MySQL thử nghiệm. |

Đặt `OTP_SMTP_HOST=false`, để trống `FCM_SERVICE_ACCOUNT` và `TRANSLATION_URL` khi chạy bộ test cục bộ. Các ca mô phỏng không kiểm chứng khả năng giao thư, giao push hay kết nối TURN ngoài mạng.

Một lượt đo `ConversationMySqlTest` với MySQL 8.4 cục bộ, mỗi tài khoản thử có một nhóm, các hội thoại còn lại là cá nhân. Hai cách đọc dùng cùng dữ liệu, mỗi trang tối đa 50 dòng. Thời gian gồm gọi service và chuyển kết quả thành JSON, chưa tính mạng hoặc hiển thị trên Android.

| Tổng hội thoại | Lượt gọi, tải hết → lọc nhóm | Byte JSON, tải hết → lọc nhóm | Thời gian, tải hết → lọc nhóm |
| ---: | ---: | ---: | ---: |
| 10 | 1 → 1 | 1.712 → 209 | 33 → 25 ms |
| 100 | 2 → 1 | 16.938 → 209 | 88 → 31 ms |
| 1.000 | 20 → 1 | 171.343 → 209 | 1.183 → 33 ms |

Trong nhóm 256 người, 10 lần đồng bộ sau khi mỗi lần có một tin mới trả tổng cộng 4.150 byte lịch sử. Khi thành viên không đổi và kết nối ổn định, bỏ 10 lượt đọc chi tiết nhóm giúp tránh tải thêm 226.400 byte JSON.

`BackendDemoLoadIT` tạo 500 người dùng, mỗi người một phiên và một WebSocket, chia vào hai nhóm, mỗi nhóm 30 tin văn bản. Sau 30 lượt đọc làm nóng, test lên lịch 50 lượt đọc mỗi giây trong 30 giây, xen kẽ danh sách hội thoại với lịch sử 30 tin. Các dòng `DEMO` ghi số kết nối còn mở, số lượt đọc, số lỗi server và p95 đo phía client qua HTTP loopback. Cần đo riêng HTTPS qua mạng, dữ liệu lớn, upload, số liệu JVM, Hikari, I/O và các dịch vụ ngoài trên máy triển khai.

</details>

<a id="van-hanh"></a>

## Vận hành và nâng cấp

| Hiện tượng | Kiểm tra trước |
| --- | --- |
| Backend không chuyển sang `healthy` | Xem `docker compose logs --tail=100 mysql backend`. Kiểm tra mật khẩu, khóa Base64, schema và quyền ghi `uploads`. |
| Đăng nhập được nhưng không tải được hội thoại | Kiểm tra BACKEND_ORIGIN, chứng chỉ HTTPS và header `Authorization`. |
| Chỉ thấy tin mới sau khi mở lại hội thoại | Kiểm tra proxy có chuyển tiếp WebSocket Upgrade ở `/ws` và giữ Bearer token khi bắt tay. |
| Không nhận OTP hoặc không gọi được | Kiểm tra SMTP cho OTP và `/api/v1/webrtc/ice-servers` cho cuộc gọi. Trạng thái `healthy` chỉ kiểm tra MySQL và kho tệp. |

<details>
<summary><strong>Nâng cấp cơ sở dữ liệu đang dùng</strong></summary>

Sao lưu trước khi thay đổi. Đối chiếu với [database/schema.sql](database/schema.sql) và chỉ áp dụng phần còn thiếu. **Không chạy lại toàn bộ script trên dữ liệu hiện có.**

- Kiểm tra `call_rooms`, `call_room_members`, `user_blocks`, cột `users.cover_file_id`, khóa ngoại `fk_user_cover` và trigger `trg_call_release_active`.
- Nếu chưa có `ai_user_preferences`, chạy [migration quyền riêng tư AI](database/migrations/20261221_ai_preferences.sql) một lần trên đúng cơ sở dữ liệu.
- Nâng cấp backend, xác nhận tình trạng dịch vụ rồi cài bản Android tương ứng.

</details>

<details>
<summary><strong>Giám sát, tài nguyên và khôi phục</strong></summary>

- **Theo dõi yêu cầu** · Dùng `X-Request-Id` để tra log. Tổng hợp `elapsedMicros` theo đường dẫn để tính p95, theo dõi 4xx, 5xx và 429. Kiểm tra thêm số WebSocket đang mở và hàng đợi OTP khi bật SMTP.
- **Tài nguyên** · `DB_POOL_MIN` mặc định là 2, `DB_POOL_MAX` là 10. Mặc định có tối đa hai tiến trình media và một luồng tạo ảnh thu nhỏ. Khi chạy Java trực tiếp, có thể điều chỉnh `APP_MEDIA_PROCESSES`. Giới hạn gửi tin, danh sách WebSocket và tác vụ nền hiện được quản lý trong từng tiến trình backend.
- **Sao lưu** · Tạm dừng ghi và tác vụ nền để sao lưu MySQL cùng volume `uploads` tại cùng thời điểm mỗi ngày. Dùng `mysqldump --single-transaction --triggers --routines --events`, mã hóa bản sao, giới hạn truy cập và lưu khóa riêng.
- **Khôi phục** · Dùng MySQL và volume mới, nạp bản sao gồm cả trigger, khôi phục tệp đúng đường dẫn và cấp quyền cho backend. Kiểm tra trạng thái dịch vụ, đăng nhập, đọc lịch sử và tải tệp có xác thực trước khi chuyển lưu lượng. Giữ bản cũ đến khi xác nhận thành công.

</details>
