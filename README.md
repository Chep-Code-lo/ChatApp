<p align="center">
  <img src="mobile/app/src/main/res/drawable-nodpi/auth_qall_logo.png" width="112" alt="Logo QALL">
</p>

<h1 align="center">QALL</h1>

<p align="center">
  Nhắn tin, chia sẻ tệp và gọi video trên Android
</p>

<p align="center">
  <strong>Android 13+</strong> &nbsp;·&nbsp; Nhóm tối đa <strong>256 thành viên</strong> &nbsp;·&nbsp; Gọi nhóm tối đa <strong>6 người</strong> &nbsp;·&nbsp; <a href="#cai-dat">Cài đặt nhanh</a>
</p>

**QALL** là ứng dụng trò chuyện thời gian thực dành cho cá nhân và nhóm. Trong cùng một cuộc trò chuyện, bạn có thể gửi tin nhắn, bắt đầu cuộc gọi, tìm lại tài liệu đã chia sẻ hoặc nhờ trợ lý AI tóm tắt những gì mình đã bỏ lỡ.

## Tính năng nổi bật

| Tính năng | Mô tả |
| --- | --- |
| **Trò chuyện** | Gửi văn bản, ảnh, video, tệp và ghi âm. Trả lời từng tin, chuyển tiếp hoặc thả cảm xúc. |
| **Bạn bè và nhóm** | Tìm bạn theo số điện thoại, mời thành viên bằng liên kết, phân quyền quản trị và chuyển quyền sở hữu nhóm. |
| **Thoại và video** | Gọi riêng hoặc gọi nhóm, chuyển camera, bật hoặc tắt mic và xem lại lịch sử cuộc gọi ngay trong hội thoại. |
| **Tìm kiếm và dịch** | Tìm tin nhắn cũ, duyệt kho tệp của từng cuộc trò chuyện và dịch từng tin theo yêu cầu. |
| **Hồ sơ và quyền riêng tư** | Xác minh email bằng OTP, tùy chỉnh ảnh đại diện và ảnh bìa, chặn liên hệ và quản lý quyền chia sẻ nội dung với AI. |

## Trợ lý AI trong cuộc trò chuyện

> **“Hôm qua nhóm đã thống nhất những gì?”**

Bạn có thể hỏi trực tiếp về nội dung cuộc trò chuyện rồi mở lại các tin nhắn nguồn để kiểm tra câu trả lời. Nếu có nhiều tin chưa đọc, bạn có thể xem bản tóm tắt gồm các quyết định, việc cần làm và thời hạn đã được nhắc đến.

Trợ lý cũng có thể sửa bản nháp, gợi ý câu trả lời và cảnh báo dấu hiệu lừa đảo. **AI mặc định tắt.** Mỗi người tự chọn có dùng AI và có cho phép chia sẻ nội dung của mình hay không. Gợi ý trả lời chỉ được gửi khi bạn bấm gửi.

## Sơ đồ hoạt động

```mermaid
flowchart TD
    A([Mở QALL]) --> B{Phiên còn hiệu lực?}
    B -->|Có| D["Danh sách hội thoại"]
    B -->|Hết phiên| C["Đăng nhập"]
    B -->|Chưa có tài khoản| R["Đăng ký và xác minh email bằng OTP"]
    R --> C
    C -->|Thành công| D
    D --> E["Mở cuộc trò chuyện riêng hoặc nhóm"]
    E --> F["Soạn và gửi tin nhắn"]
    E --> G["Bắt đầu cuộc gọi thoại hoặc video"]
    F --> H["Máy chủ kiểm tra quyền gửi và lưu tin"]
    H --> I{Người nhận đang kết nối?}
    I -->|Có| J["Nhận tin ngay qua WebSocket"]
    I -->|Không| K["Đồng bộ tin khi kết nối lại"]
    J --> L([Hiển thị tin nhắn])
    K --> L
    G --> M{Có người nhận cuộc gọi?}
    M -->|Có| N["Trò chuyện qua WebRTC"]
    M -->|Không| O["Cập nhật lịch sử cuộc gọi"]
    N -->|Kết thúc| O
    classDef action fill:#eaf4da,stroke:#68942b,color:#203314
    classDef decision fill:#e4efff,stroke:#487baa,color:#183d62
    class A,E,L,O action
    class B,I,M decision
```

<details>
<summary><strong>Xem chi tiết cách một tin nhắn đi từ máy gửi đến máy nhận</strong></summary>

```mermaid
sequenceDiagram
    participant A as Máy gửi
    participant S as Máy chủ
    participant D as MySQL
    participant B as Máy nhận
    opt Có tệp đính kèm
        A->>S: Tải tệp lên
        S-->>A: Trả về mã tệp
    end
    A->>S: Gửi tin kèm clientMessageId
    S->>D: Kiểm tra quyền và mã tin
    alt Tin mới hợp lệ
        S->>D: Lưu tin và cập nhật hội thoại
        D-->>S: Xác nhận giao dịch
        alt Máy nhận đang kết nối
            S-->>B: WebSocket · message.created
            S-->>A: Xác nhận đã lưu tin
        else Máy nhận ngoại tuyến
            S-->>A: Xác nhận đã lưu tin
            B->>S: Tải lịch sử khi kết nối lại
            S-->>B: Trả về các tin đã bỏ lỡ
        end
    else Gửi lại cùng mã và nội dung
        S-->>A: Trả lại tin đã lưu, tránh tạo bản trùng
    end
```

</details>

## Kiến trúc dự án

```mermaid
flowchart LR
    A["Ứng dụng Android"] <-->|"REST · WebSocket"| B["Spring Boot"]
    A <-->|"WebRTC"| C["Thiết bị khác"]
    B --> D[("MySQL")]
    B --> E["Kho tệp"]
    B -.-> F["Firebase · Thông báo"]
    B -.-> G["Trợ lý AI"]
    B -.-> H["LibreTranslate · Dịch thuật"]
    classDef app fill:#eaf4da,stroke:#68942b,color:#203314
    classDef server fill:#e4efff,stroke:#487baa,color:#183d62
    class A,C app
    class B,D,E server
```

| Thành phần | Vai trò |
| --- | --- |
| [Android](mobile/app) | Giao diện viết bằng Java và XML, dùng Material Design, OkHttp cho kết nối mạng và WebRTC cho cuộc gọi. |
| [Backend](backend) | Java 21 và Spring Boot xử lý xác thực, quyền truy cập và lưu tin nhắn. WebSocket chuyển sự kiện mới tới các thiết bị đang kết nối. |
| [Cơ sở dữ liệu](database/schema.sql) | MySQL 8.4 lưu tài khoản, thành viên nhóm, tin nhắn, lịch sử cuộc gọi và thông tin tệp. Tệp gốc và ảnh thu nhỏ được lưu riêng. |

<a id="cai-dat"></a>

## Cài đặt nhanh

Chuẩn bị **Git**, **Docker Compose v2**, **Android Studio** với SDK 37 và thiết bị hoặc giả lập chạy **Android 13 trở lên**. Các lệnh dưới đây dùng PowerShell.

### 1. Tải dự án và tạo cấu hình

```powershell
git clone https://github.com/Chep-Code-lo/ChatApp.git
Set-Location ChatApp
if (-not (Test-Path .env)) { Copy-Item .env.example .env }
```

Mở `.env` theo [cấu hình mẫu](.env.example). Giữ `DB_NAME=chat_app`, đặt hai mật khẩu khác nhau cho `MYSQL_ROOT_PASSWORD` và `DB_PASSWORD`. Chạy lệnh sau rồi chép hai dòng kết quả lần lượt vào `SESSION_JWT_KEY` và `OTP_HMAC_KEY`.

```powershell
$rng = [Security.Cryptography.RandomNumberGenerator]::Create()
$bytes = New-Object byte[] 32
1..2 | ForEach-Object {
    $rng.GetBytes($bytes)
    [Convert]::ToBase64String($bytes)
}
$rng.Dispose()
```

Để **đăng ký tài khoản mới** hoặc đặt lại mật khẩu, điền các biến `OTP_SMTP_*` bằng thông tin máy chủ email hỗ trợ STARTTLS. Mặc định, tính năng gửi OTP đang tắt. Giữ `.env` ngoài Git.

### 2. Khởi động backend và MySQL

```powershell
docker compose --profile backend up --build -d
docker compose --profile backend ps
```

Đợi `mysql` và `backend` cùng hiển thị `healthy`. Backend mặc định chạy tại `127.0.0.1:8080`. Docker tự nạp [schema](database/schema.sql) khi tạo volume MySQL mới. Nếu đã có dữ liệu, hãy sao lưu và kiểm tra [các bản nâng cấp](database/migrations) trước khi chạy.

### 3. Cài ứng dụng Android

1. Mở **thư mục gốc ChatApp** trong Android Studio và đồng bộ Gradle. [Gradle Daemon](gradle/gradle-daemon-jvm.properties) dùng JDK 25. Nếu gặp lỗi đường dẫn Java, kiểm tra `org.gradle.java.home` trong [gradle.properties](gradle.properties).
2. Ứng dụng mặc định kết nối tới `https://api.hackerlo.online`. Để dùng backend vừa chạy, đặt reverse proxy HTTPS mà thiết bị tin cậy trước `127.0.0.1:8080`. Chuyển tiếp `/api/v1/*` và WebSocket `/ws`, giữ header `Authorization`.
3. Đổi `BACKEND_ORIGIN` trong [Constants.java](mobile/app/src/main/java/com/example/chatapp/core/utils/Constants.java) sang địa chỉ HTTPS của bạn, ví dụ `https://chat.example.org`, không thêm dấu `/` cuối hoặc `/api/v1`.
4. Chọn thiết bị và bấm **Run**. Để tạo riêng APK, chạy `.\gradlew.bat :app:assembleDebug`. Tệp được lưu tại `mobile/app/build/outputs/apk/debug/app-debug.apk`.

<details>
<summary><strong>Cấu hình tùy chọn cho cuộc gọi, thông báo, dịch thuật và AI</strong></summary>

| Tính năng | Cấu hình |
| --- | --- |
| Cuộc gọi | Đặt `STUN_URL`. Để hỗ trợ TURN, thêm `TURN_URL` và `TURN_SECRET`. |
| Thông báo | Đặt `google-services.local.json` trong `mobile/app/`. Đặt tài khoản dịch vụ cùng dự án Firebase tại `backend/.secrets/firebase.json` và khai báo `FCM_SERVICE_ACCOUNT=/run/chatapp/firebase.json`. |
| Dịch thuật | Điền URL nhận yêu cầu dịch vào `TRANSLATION_URL`, thêm `TRANSLATION_API_KEY` nếu dịch vụ yêu cầu. |
| Trợ lý AI | Đặt `AI_ENABLED=true`, điền `AI_BASE_URL`, `AI_API_KEY` và `AI_MODEL`, sau đó bật AI trong cài đặt tài khoản. |

Sau khi sửa `.env`, chạy lại `docker compose --profile backend up -d`. Nếu thêm cấu hình Firebase cho Android, hãy build lại ứng dụng.

</details>
