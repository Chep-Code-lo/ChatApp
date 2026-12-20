# Hợp đồng REST AI

Tiền tố `/api/v1`. Mọi endpoint dưới đây yêu cầu `Authorization: Bearer <accessToken>` và JSON UTF-8. ID trên đường dẫn là số nguyên dương kiểu long, ID phản hồi dùng chuỗi thập phân. Không truyền userId. Mỗi ví dụ là một cặp request và response 200 với dữ liệu minh họa, không phải kết quả đo model.

## Quyền riêng tư

`GET /ai/settings` không cần body, trả cùng dạng với `PUT /ai/settings`. PUT yêu cầu đủ ba trường. Ngôn ngữ phải nằm trong danh sách cấu hình và bảng languages. Tắt enabled cũng tắt shareContent. Mỗi lần lưu đổi revision. Không có bản ghi nghĩa là người dùng chưa đồng ý.

```json
{"enabled":true,"shareContent":true,"language":"vi"}
```
```json
{"enabled":true,"shareContent":true,"language":"vi","revision":1,"available":true,"languages":["vi","en"],"features":["SUMMARY","RAG","SMART_REPLY","WRITING","TRANSLATION","SAFETY"]}
```

available cho biết có cấu hình và ít nhất một cờ tác vụ bật. Không bảo đảm upstream sẽ nhận khóa. Android lưu thêm lựa chọn hẹp hơn theo tài khoản và phòng trên thiết bị. Chỉ tác giả có quyền cho phép dùng tin của họ. Mặc định cả hai cờ tắt.

## Soạn thảo

`POST /ai/rewrite`. text từ 1 tới 4.000 ký tự, không trắng. mode nhận CORRECT_GRAMMAR, REWRITE, PROFESSIONAL, POLITE, FRIENDLY, SHORTEN, EXPAND, ADD_EMOJI, REMOVE_EMOJI hoặc TRANSLATE. Chế độ dịch yêu cầu targetLanguage cụ thể.

```json
{"text":"Cho em nộp muộn một hôm được không?","mode":"POLITE","targetLanguage":"vi","refresh":false}
```
```json
{"result":"Dạ, em xin phép nộp muộn một ngày được không ạ?","mode":"POLITE","cached":false}
```

Android chỉ thay nháp khi người dùng chọn sử dụng và nội dung vẫn khớp bản cũ. Các tác vụ sinh nội dung nhận refresh tùy chọn, mặc định false. Giá trị true bỏ qua lượt đọc cache.

## Gợi ý

`POST /conversations/{id}/ai/replies`. messageId tùy chọn là mốc cuối, phải thuộc phòng và có quyền. language là AUTO hoặc mã hỗ trợ. Trả đúng ba câu, mỗi câu tối đa 220 ký tự.

```json
{"messageId":"45","language":"AUTO","refresh":false}
```
```json
{"suggestions":[{"text":"Bạn định họp ở đâu?","tone":"QUESTION"},{"text":"Để mình xem lịch nhé.","tone":"FRIENDLY"},{"text":"Mình họp online được không?","tone":"ALTERNATIVE"}],"cached":false}
```

Các tone còn lại gồm POSITIVE, DECLINE, NEUTRAL, POLITE, SUPPORTIVE. Android hiển thị chip để chèn vào nháp.

## Dịch

`GET /translation/languages?limit=20` và `GET /messages/{id}/translations?targetLanguage=vi` giữ nguyên phân trang và cache chuẩn. GET trả 404 khi chưa có bản dịch chuẩn. `POST /messages/{id}/translations` nhận targetLanguage, không nhận văn bản từ máy khách. Bỏ mode giữ phản hồi cũ. Chọn STANDARD dùng dịch thông thường. AI chỉ dùng LLM. AUTO dùng AI trước, chỉ chuyển sang chuẩn khi cho phép dự phòng, lỗi thuộc nhóm được phép và quyền còn hiệu lực.

```json
{"targetLanguage":"vi","mode":"AUTO","allowStandardFallback":true,"refresh":false}
```
```json
{"messageId":"45","targetLanguage":"vi","sourceLanguage":"en","translatedText":"Hẹn gặp nhé.","mode":"AI","cached":false}
```

Không lấy kết quả AI qua GET chuẩn. Nếu trả STANDARD có thể không có cached. Android giữ văn bản gốc và cập nhật riêng hàng tin.

## Tóm tắt

`GET /conversations/{id}` bổ sung unreadToken có thể null. Giữ token đầu tiên và unreadCount trước PUT read. `POST /conversations/{id}/ai/summary` nhận scope mặc định LAST_N, limit mặc định 50, đầu vào 1–10000, server chặn theo cấu hình tối đa 200 và ngân sách. TODAY dùng ngày Việt Nam. DATE_RANGE nhận start và end là ISO Instant, lấy [start,end), không cho start trước 1970 hoặc end quá hai ngày trong tương lai. RELATED_TO_ME gồm người gửi, trả lời và nhắc tên. UNREAD dùng token có chữ ký trong 30 phút hoặc mốc server hiện tại nếu không truyền token.

```json
{"scope":"UNREAD","unreadToken":"<token lấy từ detail>","language":"vi","limit":100,"refresh":false}
```
```json
{"conversationId":"7","messageCount":1,"overview":"Nhóm có hạn nộp ngày 25/12.","keyPoints":[{"text":"Hạn nộp 25/12","messageIds":["45"],"assigneeUserId":null,"deadline":null}],"decisions":[],"actionItems":[],"openQuestions":[],"mentions":[],"topics":[],"sources":[{"messageId":"45","senderName":"An","snippet":"Hạn nộp 25/12","createdAt":"2026-12-18T10:00:00Z"}],"cached":false,"generatedBy":"LLM","truncated":false}
```

Các nhóm ý cùng kiểu Item. assigneeUserId và deadline chỉ điền khi đủ căn cứ trong actionItems. Không điều hướng bằng ID trong văn bản tự do. Dùng sources và luồng đọc gốc có xác thực.

## Hỏi đáp

`POST /conversations/{id}/ai/ask`. question 1–600 ký tự, không trắng, language và refresh tùy chọn. messageId tùy chọn cho thao tác nhấn giữ, chỉ dùng tin được phép tới mốc này. Nếu bỏ messageId, tìm kiếm bằng FULLTEXT và xếp hạng.

```json
{"question":"Deadline là ngày nào?","language":"vi"}
```
```json
{"answer":"Hạn nộp 25/12.","mode":"LLM","sources":[{"messageId":"45","senderName":"An","snippet":"Hạn nộp 25/12","createdAt":"2026-12-18T10:00:00Z"}],"cached":false}
```

CACHE trả lại kết quả có căn cứ đã kiểm tra. EXTRACTIVE trả tối đa ba đoạn trích khi tìm kiếm trực tiếp hoặc chưa cấu hình model nhưng đã bật RAG và có quyền. NOT_FOUND trả answer rỗng và sources rỗng, Android hiển thị lời giải thích theo ngôn ngữ giao diện. Lỗi quyền, hết thời gian hoặc hết quota không được coi là không tìm thấy.

## An toàn

`POST /messages/{id}/ai/safety-check`. Body tùy chọn. Mặc định LOCAL. useAi cần lựa chọn rõ ràng, tài khoản và tác giả đã cho phép, tin phù hợp, tính năng và model có sẵn. Khi AI lỗi, giữ kết quả cục bộ nếu vẫn được đọc.

```json
{"useAi":false,"language":"vi"}
```
```json
{"riskLevel":"HIGH","signals":["Thúc ép hành động ngay","Mã xác thực hoặc thông tin đăng nhập"],"explanation":"Có dấu hiệu cần thận trọng. Chưa thể kết luận đây là lừa đảo.","recommendations":["Không cung cấp mật khẩu hoặc OTP.","Xác minh yêu cầu qua kênh chính thức."],"analysisMode":"LOCAL"}
```

Mức LOW, MEDIUM, HIGH, UNKNOWN. HYBRID có thêm đánh giá ngữ nghĩa. Lời khuyên hiện dùng tiếng Anh nếu language là en, còn lại dùng tiếng Việt. Không có xác suất hay thay đổi tài khoản.

## Mã lỗi và thử gọi

| HTTP | Mã có thể gặp | Xử lý |
|---|---|---|
| 400 | VALIDATION_ERROR, AI_UNSUPPORTED_LANGUAGE, AI_SENSITIVE_CONTENT | Sửa đầu vào hoặc chọn lại nguồn |
| 401 | UNAUTHORIZED hoặc lỗi phiên hiện tại | Làm mới phiên bằng cơ chế cũ |
| 403 | AI_ACCESS_DENIED, AI_CONSENT_REQUIRED | Kiểm tra thành viên hay quyền riêng tư |
| 404 | NOT_FOUND | Kiểm tra tin hoặc bản dịch chuẩn |
| 409 | AI_SOURCE_CHANGED | Nạp lại phạm vi |
| 422 | AI_CONTEXT_EMPTY, AI_BUDGET_EXCEEDED | Chọn ít tin hơn hoặc kiểm tra quyền chia sẻ |
| 429 | RATE_LIMITED, AI_RATE_LIMITED, AI_BUDGET_EXCEEDED | Tôn trọng Retry-After nếu có, không tự lặp |
| 502, 503, 504 | AI_INVALID_RESPONSE, AI_DISABLED, AI_NOT_CONFIGURED, AI_PROVIDER_UNAVAILABLE, AI_REQUEST_CANCELLED, AI_PROVIDER_TIMEOUT, UPSTREAM_UNAVAILABLE | Giữ nháp và cung cấp nút thử lại |

```json
{"error":{"code":"AI_CONSENT_REQUIRED","message":"Cần đồng ý xử lý nội dung trước khi dùng AI."}}
```

Ví dụ trên môi trường thử độc lập, dùng token giả thay cho phiên thật.

```sh
base=http://127.0.0.1:8080/api/v1
auth='Authorization: Bearer DEMO_TOKEN'
curl -H "$auth" "$base/ai/settings"
curl -X PUT -H "$auth" -H 'Content-Type: application/json' -d '{"enabled":true,"shareContent":true,"language":"vi"}' "$base/ai/settings"
post() { curl -H "$auth" -H 'Content-Type: application/json' -d "$2" "$base/$1"; }
post ai/rewrite '{"text":"Chào bạn","mode":"FRIENDLY"}'
post conversations/7/ai/replies '{"messageId":45,"language":"AUTO"}'
post messages/45/translations '{"targetLanguage":"vi","mode":"AI"}'
post conversations/7/ai/summary '{"scope":"LAST_N","limit":50,"language":"vi"}'
post conversations/7/ai/ask '{"question":"Hạn nộp là ngày nào?"}'
post messages/45/ai/safety-check '{"useAi":false}'
```
