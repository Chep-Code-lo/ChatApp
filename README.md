<p align="center">
  <img src="mobile/app/src/main/res/drawable-nodpi/auth_qall_logo.png" width="96" alt="Logo QALL">
</p>

<h1 align="center">QALL · ChatApp</h1>

<p align="center">
  Nhắn tin riêng và theo nhóm, chia sẻ tệp, gọi thoại và gọi video trên Android.
</p>

<p align="center">
  <a href="#kien-truc">Kiến trúc</a> ·
  <a href="#chay-thu">Chạy thử</a> ·
  <a href="#ma-nguon">Mã nguồn</a> ·
  <a href="#tich-hop">Tích hợp</a> ·
  <a href="#kiem-thu">Kiểm thử</a> ·
  <a href="#van-hanh">Vận hành</a>
</p>

**QALL** là tên ứng dụng trên điện thoại. Kho mã **ChatApp** gồm [ứng dụng Android](mobile/app), [máy chủ Spring Boot](backend) và [cơ sở dữ liệu MySQL](database). Bạn có thể tự chạy máy chủ bằng Docker Compose và kết nối ứng dụng với máy chủ của mình.

| Trong ứng dụng | Bạn có thể |
| --- | --- |
| **Tài khoản** | Xác minh email bằng OTP, khôi phục mật khẩu, sửa hồ sơ, đổi ảnh đại diện và ảnh bìa. |
| **Bạn bè và nhóm** | Tìm bạn theo số điện thoại, quản lý lời mời, chặn liên hệ, tạo nhóm tối đa **256 người**, phân quyền và chia sẻ liên kết mời. |
| **Tin nhắn** | Gửi văn bản, ảnh, video, tệp và ghi âm. Trả lời, chuyển tiếp, thả cảm xúc, tìm tin cũ và xem lại tệp đã chia sẻ. |
| **Cuộc gọi** | Gọi thoại hoặc video 1–1, gọi nhóm tối đa **6 người** và xem lịch sử trong từng hội thoại. |
| **Dịch và trợ lý AI** | Dịch từng tin theo yêu cầu. Khi bật AI, bạn có thể sửa bản nháp, nhận gợi ý trả lời, tóm tắt, hỏi về lịch sử chat và kiểm tra dấu hiệu lừa đảo. |

<a id="kien-truc"></a>

## Hệ thống hoạt động thế nào?

```mermaid
flowchart LR
    A["Android A"] <-->|"WebRTC"| B["Android B"]
    A <-->|"HTTPS · WSS"| API["Spring Boot"]
    B <-->|"HTTPS · WSS"| API
    API --> DB[("MySQL 8.4")]
    API --> FS["Kho tệp uploads"]
    API -.-> MAIL["SMTP · Gửi OTP"]
    API -.-> PUSH["Firebase · Thông báo"]
    API -.-> AI["Trợ lý AI"]
    API -.-> TR["LibreTranslate"]
    classDef device fill:#e6f6d8,stroke:#579135,color:#1a4218
    classDef core fill:#e4efff,stroke:#487baa,color:#183d62
    class A,B device
    class API,DB,FS core
```

- **REST** dưới `/api/v1` xử lý đăng nhập, gửi tin, tải tệp và đọc lịch sử. **WebSocket** tại `/ws` báo tin mới và chuyển tín hiệu cuộc gọi tới các phiên đang kết nối.
- **MySQL** lưu tài khoản, hội thoại, tin nhắn và thông tin tệp. Volume **`uploads`** chứa tệp gốc, ảnh thu nhỏ và hàng đợi phục hồi.
- **WebRTC** truyền âm thanh và hình ảnh giữa các thiết bị. Khi hai máy không thể kết nối trực tiếp, TURN có thể chuyển tiếp dữ liệu.
- Các đường nét đứt dẫn tới dịch vụ cần cấu hình riêng. Dịch tin nhắn bằng LibreTranslate hoạt động độc lập với trợ lý AI.

<a id="gui-tin"></a>

<details>
<summary><strong>Theo dõi một tin nhắn từ lúc bấm Gửi đến khi người nhận nhìn thấy</strong></summary>

```mermaid
sequenceDiagram
    participant A as Máy gửi
    participant S as Backend
    participant D as MySQL
    participant B as Máy nhận
    opt Tin có tệp đính kèm
        A->>S: POST /files
        S-->>A: Mã tệp
    end
    A->>S: POST /conversations/{id}/messages
    S->>D: Kiểm tra quyền và clientMessageId
    alt Tin mới hợp lệ
        S->>D: Lưu tin và cập nhật hội thoại
        D-->>S: Giao dịch thành công
        S-->>B: WebSocket · message.created
        S-->>A: HTTP 201 · Tin mới
    else Thử lại cùng mã và nội dung
        S-->>A: HTTP 200 · Tin đã lưu
    end
```

Các đường dẫn REST trong sơ đồ đã lược bỏ `/api/v1`. Máy khách gửi `Authorization: Bearer <accessToken>` khi gọi API cần đăng nhập và khi bắt tay WebSocket.

- **Mất kết nối khi gửi** · Giữ nguyên `clientMessageId` và mã tệp khi chưa biết kết quả. Cặp người gửi và mã tin là duy nhất. Backend kiểm tra lại quyền, loại tin, nội dung, tin được trả lời và trạng thái chuyển tiếp. Chỉ tải lại ghi âm khi nhận `VOICE_UPLOAD_MISSING`.
- **Người nhận đang ngoại tuyến** · Khi kết nối lại, Android tải lịch sử qua REST. Thông báo FCM có thể đến trễ hoặc bị bỏ lỡ.
- **Mở tab Nhóm** · Android gọi `GET /api/v1/conversations?type=GROUP&limit=50`. Con trỏ phân trang chỉ dùng với cùng bộ lọc. Ứng dụng tải lại thành viên khi mở hội thoại, kết nối lại hoặc có thay đổi thành viên.

Đọc theo thứ tự [ChatData](mobile/app/src/main/java/com/example/chatapp/chat/ChatData.java) → [ChatMessageController](backend/src/main/java/com/example/chatapp/chat/controller/ChatMessageController.java) → [MessageSendService](backend/src/main/java/com/example/chatapp/chat/service/MessageSendService.java) → [SocketRegistry](backend/src/main/java/com/example/chatapp/realtime/SocketRegistry.java).

</details>

<details>
<summary><strong>Xem quan hệ giữa tài khoản, hội thoại, tin nhắn và cuộc gọi</strong></summary>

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

- `conversations.type` phân biệt chat riêng (`DIRECT`) và nhóm (`GROUP`). `conversation_members` lưu vai trò, mốc đã đọc và số tin chưa đọc của từng người.
- `calls` và `active_calls` quản lý thoại 1–1. Video 1–1 và cuộc gọi nhóm dùng `call_rooms` và `call_room_members`.
- `ai_user_preferences` lưu lựa chọn riêng tư. `ai_daily_usage` theo dõi mức sử dụng AI theo ngày.

Xem [schema đầy đủ](database/schema.sql) để tra các cột, khóa ngoại, chỉ mục và trigger.

</details>

<a id="chay-thu"></a>

## Chạy thử từ máy mới

Các lệnh PowerShell bên dưới chạy tại **thư mục gốc ChatApp**. Chọn phần bạn cần trước khi cài đặt.

| Mục tiêu | Cần chuẩn bị |
| --- | --- |
| Chạy MySQL và backend | Docker có Compose v2. [Dockerfile](backend/Dockerfile) đã cài Java 21, FFmpeg và ffprobe. |
| Đăng ký tài khoản mới | Máy chủ SMTP hỗ trợ STARTTLS và địa chỉ email nhận được OTP. |
| Chạy ứng dụng Android | Android Studio, SDK 37, thiết bị thật hoặc giả lập từ Android 13 (API 33) và địa chỉ HTTPS mà thiết bị truy cập được. |

> **Đã có dữ liệu?** Hãy [kiểm tra các thay đổi cơ sở dữ liệu](#nang-cap) trước khi nâng cấp backend. Compose chỉ nạp `schema.sql` khi tạo volume MySQL mới.

### 1. Tạo cấu hình máy chủ

```powershell
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
```

Mở `.env` và điền các giá trị theo [tệp mẫu](.env.example). Giữ các khóa đang dùng nếu đây là môi trường đã chạy.

- Giữ `DB_NAME=chat_app` và `DB_USER=chatapp` cho lần cài mặc định. Đặt hai mật khẩu khác nhau cho `MYSQL_ROOT_PASSWORD` và `DB_PASSWORD`.
- Tạo hai khóa ngẫu nhiên bằng lệnh dưới đây. Chép dòng đầu vào `SESSION_JWT_KEY`, dòng sau vào `OTP_HMAC_KEY`. Mỗi khóa là chuỗi Base64 của 32 byte.
- Để gửi OTP, đặt `OTP_SMTP_HOST`, `OTP_SMTP_PORT`, `OTP_SMTP_USERNAME`, `OTP_SMTP_PASSWORD` và `OTP_SMTP_FROM`. Giá trị mặc định `OTP_SMTP_HOST=false` tắt gửi email.

```powershell
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
$bytes = New-Object byte[] 32
1..2 | ForEach-Object {
    $rng.GetBytes($bytes)
    [Convert]::ToBase64String($bytes)
}
$rng.Dispose()
```

Giữ `.env`, khóa AI và tài khoản dịch vụ Firebase ngoài Git và APK.

### 2. Khởi động MySQL và backend

```powershell
docker compose --profile backend config --quiet
docker compose --profile backend up --build -d
docker compose --profile backend ps
```

Đợi cả `mysql` và `backend` hiển thị **healthy**. Mặc định, [Docker Compose](docker-compose.yml) chỉ mở hai cổng trên máy chủ tại `127.0.0.1:3306` và `127.0.0.1:8080`. Nếu dịch vụ chưa sẵn sàng, chạy `docker compose logs --tail=100 mysql backend`.

<details>
<summary><strong>Chạy backend trực tiếp bằng Maven</strong></summary>

Cài JDK 21 và Maven. Đảm bảo `ffmpeg` và `ffprobe` có trong `PATH`. Có thể dùng `docker compose up -d mysql` để chỉ chạy MySQL hoặc tự nạp [schema](database/schema.sql) vào MySQL 8.4 mới.

Truyền `DB_USER`, `DB_PASSWORD`, hai khóa và cấu hình dịch vụ qua môi trường Java hoặc IDE. Maven không tự đọc `.env` của Compose. Nếu đổi địa chỉ MySQL, đặt `DB_URL` thay cho `jdbc:mysql://localhost:3306/chat_app?connectionTimeZone=UTC`. Java cần quyền đọc và ghi `UPLOAD_DIR`, mặc định là `./uploads`.

```powershell
Set-Location backend
mvn -B -ntp verify
java -jar target/chatapp-backend-0.0.1-SNAPSHOT.jar
```

</details>

### 3. Trỏ Android tới đúng máy chủ

**Ứng dụng mặc định gọi `https://api.hackerlo.online`.** Nếu muốn dùng backend vừa khởi động, hãy đổi địa chỉ trước khi đăng nhập bằng tài khoản thử.

1. [Cấu hình reverse proxy](#proxy) với chứng chỉ HTTPS được Android tin cậy. Chuyển tiếp `/api/v1/*` và WebSocket `/ws` tới backend. Giữ header `Authorization` và chặn `/internal/*`.
2. Đổi `BACKEND_ORIGIN` trong [Constants.java](mobile/app/src/main/java/com/example/chatapp/core/utils/Constants.java), ví dụ `https://chat.example.org`. Chỉ nhập giao thức và tên máy chủ, có thể kèm cổng. Bỏ dấu `/` cuối và phần `/api/v1`. Đăng nhập và đăng xuất cũng dùng địa chỉ này.
3. Mở **thư mục gốc ChatApp** trong Android Studio. [settings.gradle.kts](settings.gradle.kts) đã ánh xạ module `:app` tới `mobile/app`. Đồng bộ Gradle, chọn thiết bị và bấm **Run**. Nếu dùng ADB, có thể cài bằng lệnh dưới đây.

```powershell
.\gradlew.bat :app:installDebug
```

Chạy `.\gradlew.bat :app:assembleDebug` để tạo riêng APK tại `mobile/app/build/outputs/apk/debug/app-debug.apk`. Bản debug có thể chạy khi chưa cấu hình Firebase.

### 4. Thử gửi tin trên hai thiết bị

| Thao tác | Kết quả mong đợi |
| --- | --- |
| Đăng ký hai tài khoản A và B, xác minh OTP, đăng nhập rồi kết bạn. | Cả hai thấy nhau trong danh sách bạn bè. |
| A gửi một câu và một ảnh khi B đang mở hội thoại. | B thấy tin ngay. Mở lại hội thoại vẫn thấy cả văn bản và ảnh. |
| B trả lời câu của A và thả cảm xúc vào ảnh. | A thấy trích dẫn đúng câu và cảm xúc trên đúng ảnh. |
| Tắt mạng trên B, gửi thêm một tin từ A rồi kết nối lại B. | B tải được tin đã bỏ lỡ. |

<a id="ma-nguon"></a>

## Tìm mã nguồn theo tính năng

```text
ChatApp/
├── mobile/app/             Ứng dụng Android, giao diện và kiểm thử
├── backend/                REST API, WebSocket và xử lý nghiệp vụ
├── database/               Schema MySQL và các bản nâng cấp
├── gradle/                 Gradle Wrapper và phiên bản thư viện
├── .github/workflows/      Kiểm thử tự động
├── docker-compose.yml      MySQL, backend và các volume
└── .env.example            Cấu hình mẫu cho máy chủ
```

**Android** dùng Java, XML, Material và OkHttp. Bắt đầu từ [MainActivity](mobile/app/src/main/java/com/example/chatapp/MainActivity.java), [giao diện](mobile/app/src/main/res/layout) hoặc [cấu hình module](mobile/app/build.gradle.kts). **Backend** dùng Java 21, Spring Boot 4.0.9, Spring Security, JPA và JDBC. Xem [ChatAppApplication](backend/src/main/java/com/example/chatapp/ChatAppApplication.java), [pom.xml](backend/pom.xml) và [application.properties](backend/src/main/resources/application.properties).

| Tính năng | Android | Backend |
| --- | --- | --- |
| Đăng nhập, phiên, hồ sơ | [auth](mobile/app/src/main/java/com/example/chatapp/auth) · [core/storage](mobile/app/src/main/java/com/example/chatapp/core/storage) | [auth](backend/src/main/java/com/example/chatapp/auth) · [user](backend/src/main/java/com/example/chatapp/user) · [security](backend/src/main/java/com/example/chatapp/common/security) |
| Bạn bè và nhóm | [group](mobile/app/src/main/java/com/example/chatapp/group) | [GroupController](backend/src/main/java/com/example/chatapp/group/GroupController.java) |
| Hội thoại và tin nhắn | [chat](mobile/app/src/main/java/com/example/chatapp/chat) · [ChatOutbox](mobile/app/src/main/java/com/example/chatapp/chat/ChatOutbox.java) | [chat](backend/src/main/java/com/example/chatapp/chat) · [realtime](backend/src/main/java/com/example/chatapp/realtime) |
| Tệp và ghi âm | [media](mobile/app/src/main/java/com/example/chatapp/media) · [ChatVoiceComposer](mobile/app/src/main/java/com/example/chatapp/chat/ChatVoiceComposer.java) | [media](backend/src/main/java/com/example/chatapp/media) |
| Cuộc gọi và thông báo | [RoomController](mobile/app/src/main/java/com/example/chatapp/chat/RoomController.java) · [core/push](mobile/app/src/main/java/com/example/chatapp/core/push) | [call](backend/src/main/java/com/example/chatapp/call) · [FcmClient](backend/src/main/java/com/example/chatapp/common/push/FcmClient.java) |
| AI và dịch | [ChatAi](mobile/app/src/main/java/com/example/chatapp/chat/ChatAi.java) · [ChatTranslation](mobile/app/src/main/java/com/example/chatapp/chat/ChatTranslation.java) | [ai](backend/src/main/java/com/example/chatapp/ai) · [translation](backend/src/main/java/com/example/chatapp/translation) |

<details>
<summary><strong>Quy tắc tài khoản, quyền nhóm và API cũ</strong></summary>

- Tên hiển thị và tên nhóm dài tối đa 100 điểm mã Unicode. Giới hạn 256 thành viên bao gồm chủ nhóm.
- Trước khi vô hiệu hóa tài khoản, chủ nhóm phải chuyển quyền hoặc rời nhóm chỉ còn mình để đóng nhóm. Máy chủ thu hồi các phiên, xóa tiểu sử, gỡ ảnh hồ sơ, cho tài khoản rời nhóm và thu hồi liên kết mời đã tạo. Bản ghi tài khoản và lịch sử tin nhắn vẫn được giữ.
- Khi một bên chặn bên kia, ảnh đại diện và ảnh bìa cá nhân bị ẩn. Quyền xem tệp trong hội thoại vẫn phụ thuộc vào tư cách thành viên.
- Backend hỗ trợ API cũ dưới `/api/v1/direct-chat` và socket `/api/v1/direct-chat/events`. Yêu cầu gửi văn bản dùng chung dịch vụ với API mới và giữ định dạng phản hồi cũ.

</details>

<a id="tich-hop"></a>

## Dịch vụ tích hợp

Chọn dịch vụ theo tính năng cần thử. Sau khi sửa `.env`, áp dụng cấu hình bằng `docker compose --profile backend up -d --no-deps backend` khi MySQL đang chạy.

| Tính năng | Cấu hình phía máy chủ | Cách kiểm tra |
| --- | --- | --- |
| Gọi thoại và video | `STUN_URL`. Với TURN, thêm `TURN_URL` và `TURN_SECRET`. | `GET /api/v1/webrtc/ice-servers` trả cấu hình ICE. Thử gọi giữa hai mạng khác nhau. |
| Thông báo Firebase | Đặt tài khoản dịch vụ ở `backend/.secrets/firebase.json`, khai báo `FCM_SERVICE_ACCOUNT=/run/chatapp/firebase.json` trong Compose. | Cấu hình Android cùng dự án Firebase, cấp quyền thông báo rồi gửi tin khi ứng dụng ở nền. |
| Dịch tin nhắn | `TRANSLATION_URL` là URL POST đầy đủ của dịch vụ tương thích LibreTranslate. Thêm `TRANSLATION_API_KEY` nếu cần. | Chọn dịch một tin. Khi chưa cấu hình, vẫn xem được bản dịch đã lưu, yêu cầu mới trả 503. |
| Trợ lý AI | Đặt `AI_BASE_URL`, `AI_API_KEY`, `AI_MODEL`, chọn `AI_API_MODE=CHAT_COMPLETIONS` hoặc `RESPONSES` và bật `AI_ENABLED=true`. | Xem `GET /api/v1/ai/settings`, bật AI cho tài khoản rồi thử sửa một bản nháp. |

Chỉ dùng dịch vụ AI và dịch thuật được phép xử lý nội dung trò chuyện. Để kiểm tra kết nối, dùng dữ liệu thử không chứa thông tin riêng tư.

<details>
<summary><strong>AI · Quyền riêng tư, gợi ý trả lời và hạn mức</strong></summary>

**Dùng AI** và **chia sẻ nội dung** là hai lựa chọn độc lập, mặc định đều tắt. Người yêu cầu cần bật AI. Tác giả tin nhắn quyết định có cho phép chia sẻ hay không. [AiContextRepository](backend/src/main/java/com/example/chatapp/ai/repository/AiContextRepository.java) lọc ngữ cảnh theo tư cách thành viên và quyền chia sẻ.

1. Dùng hai tài khoản thử. Gửi một câu hỏi văn bản mà tác giả cho phép chia sẻ.
2. Mở **Gợi ý trả lời** và chọn một câu. Ứng dụng chèn câu đó vào bản nháp và chờ người dùng bấm gửi.
3. Thử ảnh, ghi âm, tin chuyển tiếp hoặc tin chưa được phép chia sẻ. Hệ thống không thay tin đích bằng một tin cũ hơn.

`POST /api/v1/conversations/{id}/ai/replies` yêu cầu `messageId` và có thể trả `AI_CONTEXT_EMPTY` khi tin đích không đủ điều kiện, `AI_CONSENT_REQUIRED` khi thiếu sự đồng ý hoặc `AI_ACCESS_DENIED` khi không được đọc nội dung. Tóm tắt theo ngày dùng giờ Việt Nam (UTC+7), từ 00:00 ngày đầu đến trước 00:00 ngày sau ngày cuối.

Khi lưu bằng `PUT /api/v1/ai/settings`, gửi `expectedRevision` bằng `revision` vừa đọc, dùng 0 nếu chưa có bản ghi. Khi nhận 409 `AI_SETTINGS_CHANGED`, tải lại cài đặt và chờ người dùng xác nhận. Các bản Android cũ thiếu trường này cần được cập nhật cùng backend.

**Hạn mức** tính theo ngày UTC. `AI_DAILY_TOKEN_BUDGET` mặc định là 300.000 token mỗi người và `AI_GLOBAL_DAILY_TOKEN_BUDGET` là 3.000.000 token toàn hệ thống. Trong cùng giao dịch, backend khóa bộ đếm chung trước bộ đếm cá nhân, giữ trước số token ước tính rồi đối soát với nhà cung cấp. Khi yêu cầu bị từ chối rõ ràng và đã hết phương án dự phòng, cả hai hạn mức được hoàn token nhưng vẫn tính lượt gọi. Nếu chưa rõ kết quả, hệ thống giữ số đã đặt trước.

Đặt giới hạn chi phí riêng tại nhà cung cấp. Dùng `AI_SMART_REPLY_ENABLED=false` để tắt gợi ý hoặc `AI_ENABLED=false` để tắt toàn bộ AI.

</details>

<details>
<summary><strong>Firebase · Cấu hình Android và máy chủ</strong></summary>

- Đặt `google-services.local.json` hoặc `google-services.json` trong `mobile/app/` rồi build lại. Git bỏ qua cả hai tệp. Khi thiếu tệp, Android bỏ qua đăng ký nhận thông báo.
- Máy chủ chạy Java trực tiếp cần đường dẫn tài khoản dịch vụ trên máy. Khi `FCM_SERVICE_ACCOUNT` trống, backend tắt push. Google Auth cấp và làm mới access token.
- Trước khi phát hành, giới hạn khóa Android trong Google Cloud Console theo tên gói `com.example.chatapp` và SHA-1 của chứng chỉ ký hợp lệ. Dùng `.\gradlew.bat :app:signingReport` cho bản cục bộ và chứng chỉ Play App Signing trên Play Console nếu có. Kiểm tra lại Firebase sau khi đổi giới hạn. Xóa tệp khỏi bản hiện tại vẫn để lại lịch sử Git và cấu hình cũ trên Cloud.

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

## Kiểm thử và CI

| Phạm vi | Lệnh PowerShell | Điều kiện |
| --- | --- | --- |
| [Logic Android](mobile/app/src/test) | `.\gradlew.bat :app:testDebugUnitTest` | Chạy trên JVM |
| [Giao diện và tích hợp Android](mobile/app/src/androidTest) | `.\gradlew.bat :app:connectedDebugAndroidTest` | Máy thật hoặc giả lập API 33 trở lên |
| [Backend](backend/src/test) | `mvn -f backend/pom.xml -B -ntp verify` | JDK 21 và Maven |

Một số bài kiểm thử Android đối chiếu trực tiếp tên miền mặc định, ví dụ [LoginApiTest](mobile/app/src/androidTest/java/com/example/chatapp/auth/LoginApiTest.java). Kiểm tra các giá trị kỳ vọng này nếu đã đổi máy chủ.

[GitHub Actions](.github/workflows/ci.yml) chạy khi mở hoặc cập nhật pull request, đẩy lên `main` hoặc kích hoạt thủ công. CI kiểm tra Compose, chạy kiểm thử backend trên MySQL riêng, chạy unit test Android và đóng gói APK ứng dụng cùng APK kiểm thử. Các bài kiểm thử giao diện cần chạy riêng trên thiết bị hoặc giả lập.

<details>
<summary><strong>Kiểm thử tích hợp với MySQL</strong></summary>

**Chỉ chạy trên dữ liệu thử nghiệm có thể xóa.** Dùng MySQL tách biệt, nạp bản sao của `schema.sql` và đổi tên trong cả `CREATE DATABASE` lẫn `USE` theo từng bộ kiểm thử. Chạy các lệnh Maven dưới đây từ thư mục `backend`.

| Bộ test | Cấu hình |
| --- | --- |
| Chat, Media, Call, WebSocket và dịch | `CHAT_SEND_TEST_DB_URL`, `CHAT_SEND_TEST_DB_USER`, `CHAT_SEND_TEST_DB_PASSWORD`. Thêm `MEDIA_TOOLS_TEST=true` để chạy ca dùng FFmpeg thật. |
| Danh sách nhóm và đồng bộ tin | Thêm `CHAT_DIRECTORY_BENCHMARK=true` cho `ConversationMySqlTest` trên MySQL thử nghiệm riêng. Ca đo tạo 999 hội thoại cá nhân và một nhóm, so sánh số lần gọi service cùng số byte JSON, sau đó đo phần lịch sử và thông tin thành viên trong nhóm 256 người. |
| AI | `AI_TEST_DB_URL=jdbc:mysql://127.0.0.1:3306/chat_app?connectionTimeZone=UTC`, `AI_TEST_DB_USER`, `AI_TEST_DB_PASSWORD`. Dùng tiến trình MySQL riêng trên máy thử vì tên schema trùng với tên mặc định. Bật `AI_TEST_BENCHMARK=true` để chạy thêm benchmark. Bộ kiểm thử dùng dịch vụ mô phỏng cục bộ, không cần khóa thật. |
| DIRECT cũ | `DIRECT_CHAT_TEST_DB_URL`, `DIRECT_CHAT_TEST_DB_USER`, `DIRECT_CHAT_TEST_DB_PASSWORD` với schema riêng. |
| Nhóm và bạn bè | `GROUP_TEST_PORT`, `GROUP_TEST_USER`, `GROUP_TEST_PASSWORD` với `chat_group_test` trên 127.0.0.1. |
| OTP và phiên | Chạy riêng `mvn -Dtest=OtpFlowIT test` và `mvn -Dtest=SessionLifecycleIT test`. Mỗi lần dùng schema trống riêng với `OTP_IT_URL=jdbc:mysql://127.0.0.1:3306/otp_it_1?connectionTimeZone=UTC`, thay số cuối tên schema cho lượt sau. Dùng `DB_USER` và `DB_PASSWORD` của MySQL thử nghiệm. |
| Tải demo | Chạy riêng `mvn -Dtest=BackendDemoLoadIT test` với `CHAT_LOAD_TEST_DB_URL=jdbc:mysql://127.0.0.1:3306/chat_load_test?connectionTimeZone=UTC`. Cần schema thử nghiệm mới, trống, và `DB_USER`, `DB_PASSWORD` của MySQL thử nghiệm. |

Đặt `OTP_SMTP_HOST=false`, để trống `FCM_SERVICE_ACCOUNT` và `TRANSLATION_URL` khi chạy bộ test cục bộ. Các ca mô phỏng không kiểm chứng khả năng giao thư, giao push hay kết nối TURN ngoài mạng.

Xem số ca `skipped` trong báo cáo Maven. Một số bộ kiểm thử chỉ chạy khi có đủ biến môi trường.

</details>

<details>
<summary><strong>Kết quả đo danh sách nhóm và kịch bản kiểm thử tải</strong></summary>

Kết quả đã ghi nhận từ `ConversationMySqlTest` trên MySQL 8.4 cục bộ dùng một nhóm cho mỗi tài khoản thử. Các hội thoại còn lại là cá nhân. Hai cách đọc dùng cùng dữ liệu, mỗi trang tối đa 50 dòng. Thời gian gồm gọi service và chuyển kết quả thành JSON, chưa tính mạng hoặc hiển thị trên Android.

| Tổng hội thoại | Lượt gọi, tải hết → lọc nhóm | Byte JSON, tải hết → lọc nhóm | Thời gian, tải hết → lọc nhóm |
| ---: | ---: | ---: | ---: |
| 10 | 1 → 1 | 1.712 → 209 | 33 → 25 ms |
| 100 | 2 → 1 | 16.938 → 209 | 88 → 31 ms |
| 1.000 | 20 → 1 | 171.343 → 209 | 1.183 → 33 ms |

Trong nhóm 256 người, 10 lần đồng bộ sau khi mỗi lần có một tin mới trả tổng cộng 4.150 byte lịch sử. Khi thành viên không đổi và kết nối ổn định, bỏ 10 lượt đọc chi tiết nhóm giúp tránh tải thêm 226.400 byte JSON.

`BackendDemoLoadIT` tạo 500 người dùng, mỗi người một phiên và một WebSocket, chia vào hai nhóm, mỗi nhóm 30 tin văn bản. Sau 30 lượt đọc làm nóng, test lên lịch 50 lượt đọc mỗi giây trong 30 giây, xen kẽ danh sách hội thoại với lịch sử 30 tin. Các dòng `DEMO` ghi số kết nối còn mở, số lượt đọc, số lỗi server và p95 đo phía client qua HTTP loopback. Cần đo riêng HTTPS qua mạng, dữ liệu lớn, upload, số liệu JVM, Hikari, I/O và các dịch vụ ngoài trên máy triển khai.

</details>

<a id="van-hanh"></a>

## Vận hành và xử lý sự cố

| Hiện tượng | Kiểm tra trước |
| --- | --- |
| Backend chưa `healthy` | Xem log MySQL và backend. Kiểm tra mật khẩu, khóa Base64, schema và quyền ghi `uploads`. `GET /internal/health` chỉ dùng nội bộ qua loopback để kiểm tra MySQL và kho tệp. |
| Android không kết nối được | Kiểm tra `BACKEND_ORIGIN`, chứng chỉ HTTPS và địa chỉ mà thiết bị truy cập được. `localhost` trên điện thoại trỏ về chính điện thoại. |
| Chỉ thấy tin mới khi mở lại hội thoại | Kiểm tra WebSocket Upgrade tại `/ws` và header `Authorization` ở proxy. |
| Không nhận được OTP hoặc không gọi được | Kiểm tra SMTP và cấu hình ICE tương ứng. Hai dịch vụ này có thể chưa sẵn sàng dù backend đã `healthy`. |
| Gradle báo sai JDK | [Gradle Wrapper](gradle/wrapper/gradle-wrapper.properties) dùng 9.6.0, [daemon](gradle/gradle-daemon-jvm.properties) dùng JDK 25. Kiểm tra đường dẫn Windows `org.gradle.java.home` trong [gradle.properties](gradle.properties). |

<a id="nang-cap"></a>

### Nâng cấp MySQL đang có dữ liệu

**Sao lưu MySQL và volume `uploads` trước khi thay đổi.** Hibernate dùng `validate`, Flyway đang tắt. Đối chiếu với [database/schema.sql](database/schema.sql) và chỉ bổ sung phần còn thiếu. Không chạy lại toàn bộ schema trên cơ sở dữ liệu đang dùng.

1. Kiểm tra `call_rooms`, `call_room_members`, `user_blocks`, cột `users.cover_file_id`, khóa ngoại `fk_user_cover` và trigger `trg_call_release_active`.
2. Nếu thiếu `ai_user_preferences`, chạy [20261221_ai_preferences.sql](database/migrations/20261221_ai_preferences.sql) một lần trên đúng cơ sở dữ liệu.
3. Trước khi triển khai backend, áp dụng [20261222_ai_daily_usage.sql](database/migrations/20261222_ai_daily_usage.sql). Script có thể chạy lại và bảng này nên được giữ nếu quay về backend cũ. Bản cài mới đã có cả hai bảng.
4. Kiểm tra trạng thái backend rồi cập nhật Android, đặc biệt các bản cũ chưa gửi `expectedRevision` khi lưu cài đặt AI.

<a id="proxy"></a>

<details>
<summary><strong>Reverse proxy · HTTPS, WebSocket và địa chỉ IP</strong></summary>

Compose đặt `SERVER_FORWARD_HEADERS_STRATEGY=native`. Đặt `TRUSTED_PROXY_REGEX` chỉ khớp với địa chỉ proxy mà Tomcat nhìn thấy. Kiểm tra gateway của container đang chạy bằng lệnh sau.

```powershell
docker inspect --format '{{range .NetworkSettings.Networks}}{{println .Gateway}}{{end}}' (docker compose --profile backend ps -q backend)
```

Nếu Caddy trên máy chủ đi qua gateway `172.18.0.1`, có thể dùng `127[.]0[.]0[.]1|::1|172[.]18[.]0[.]1`. Kiểm tra lại khi tạo mạng mới. Ví dụ Caddy nhận kết nối trực tiếp, thay tên miền mẫu bằng tên thực của bạn.

```caddyfile
chat.example.org {
    @chat path /api/v1/* /ws
    handle @chat {
        reverse_proxy 127.0.0.1:8080 {
            header_up -Forwarded
            header_up X-Forwarded-For {remote_host}
            header_up X-Real-IP {remote_host}
        }
    }
    handle {
        respond 404
    }
}
```

Nếu dùng CDN, chỉ nhận IP từ header của CDN khi địa chỉ kết nối thuộc dải đã xác minh. Với môi trường Oracle đang dùng Cloudflare, giữ các quy tắc Cloudflare hiện có.

Giới hạn đăng nhập tính trong 15 phút, tối đa 10 lần sai theo số điện thoại đã chuẩn hóa và 5 lần sai cho mỗi cặp số điện thoại và IP. Đăng nhập thành công xóa bộ đếm lỗi của tài khoản. Hai WebSocket đều giới hạn 40 khung văn bản mỗi giây trên mỗi kết nối.

</details>

<details>
<summary><strong>Hạn mức tệp và phục hồi sau khi khởi động lại</strong></summary>

- `STORAGE_PER_USER=1GB` tính theo dung lượng gốc của cả tệp chờ và tệp đã gắn. `STORAGE_MIN_FREE=2GB` giữ khoảng trống trên ổ đĩa. Khi vượt hạn mức, máy chủ từ chối tải thêm và giữ nguyên dữ liệu cũ.
- Mỗi giờ, hệ thống dọn tệp chờ quá 24 giờ và ảnh cũ không còn tham chiếu. Khi thay hoặc gỡ ảnh hồ sơ hay ảnh nhóm, máy chủ chỉ xóa bản gốc và ảnh thu nhỏ sau khi giao dịch thành công và không còn hồ sơ, nhóm hoặc tin nhắn sử dụng ảnh.
- Giữ nguyên thư mục `UPLOAD_DIR` trên volume lưu tệp cùng ba thư mục ẩn `.push`, `.deletes` và `.retry`. Chỉ chạy một tiến trình gửi cho mỗi thư mục `.push`. Máy chủ lưu tác vụ sau khi giao dịch thành công, kiểm tra lại người nhận mỗi lần thử và dùng dấu vân tay token để xác định lần gửi cần thử lại.
- Thông báo cuộc gọi hết hạn sau 30 giây, các loại khác sau 1 giờ. Tiến trình dừng trước khi ghi tác vụ có thể làm mất thông báo. Nếu dừng sau khi Firebase nhận yêu cầu nhưng trước khi xóa tác vụ, thông báo có thể bị gửi trùng.
- Theo dõi log `Push pending` theo `FCM_METRICS_MS`. Khi hàng đợi đầy, tác vụ chờ trên đĩa. Khi chạm `FCM_MAX_PENDING`, máy chủ ghi `rejected` và bỏ thông báo mới. Nếu đĩa lỗi, hệ thống chỉ thử lại trong bộ nhớ.
- `.deletes` lưu danh sách tệp trước khi xóa bản ghi. Khi phục hồi, máy chủ đối chiếu ID với MySQL và giữ tệp có bản ghi còn tồn tại. `.retry` lưu các lượt xóa tệp tạm chưa thành công.

</details>

<details>
<summary><strong>Giám sát, tài nguyên và khôi phục</strong></summary>

- **Theo dõi yêu cầu** · Dùng `X-Request-Id` để tra log. Tổng hợp `elapsedMicros` theo đường dẫn để tính p95, theo dõi 4xx, 5xx và 429. Kiểm tra thêm số WebSocket đang mở và hàng đợi OTP khi bật SMTP.
- **Tài nguyên** · `DB_POOL_MIN` mặc định là 2, `DB_POOL_MAX` là 10. Mặc định có tối đa hai tiến trình media và một luồng tạo ảnh thu nhỏ. Khi chạy Java trực tiếp, có thể điều chỉnh `APP_MEDIA_PROCESSES`. Giới hạn gửi tin, danh sách WebSocket và tác vụ nền hiện được quản lý trong từng tiến trình backend.
- **Sao lưu** · Tạm dừng ghi và tác vụ nền để sao lưu MySQL cùng volume `uploads` tại cùng thời điểm mỗi ngày. Dùng `mysqldump --single-transaction --triggers --routines --events`, mã hóa bản sao, giới hạn truy cập và lưu khóa riêng.
- **Khôi phục** · Dùng MySQL và volume mới, nạp bản sao gồm cả trigger, khôi phục tệp đúng đường dẫn và cấp quyền cho backend. Kiểm tra trạng thái dịch vụ, đăng nhập, đọc lịch sử và tải tệp có xác thực trước khi chuyển lưu lượng. Giữ bản cũ đến khi xác nhận thành công.

</details>
