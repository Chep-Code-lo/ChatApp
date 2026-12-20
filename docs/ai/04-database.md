# Dữ liệu AI trên MySQL 8.4

## Cài đặt và nâng cấp

Khởi tạo mới bằng `database/schema.sql`. Với cơ sở dữ liệu đã có dữ liệu, sao lưu và thử khôi phục trên môi trường độc lập. Kiểm tra `SHOW TABLES LIKE 'ai_user_preferences'` trước khi chạy một lần [migration](../../database/migrations/20261221_ai_preferences.sql) trên đúng schema. Flyway đang tắt. Không chạy lại toàn bộ schema và không sửa bản migration đã triển khai.

```sh
mysql --default-character-set=utf8mb4 -u <migration_user> -p chat_app < database/migrations/20261221_ai_preferences.sql
```

Kiểm tra `SHOW CREATE TABLE ai_user_preferences` và `SHOW INDEX FROM messages`. Tài khoản ứng dụng cần quyền đọc, thêm và cập nhật tùy chọn. Bản cũ có thể chạy cùng bảng mới. Khi rollback, tắt AI rồi chuyển về bản cũ, giữ lại bảng để bảo toàn lựa chọn của người dùng.

```mermaid
erDiagram
    users ||--o| ai_user_preferences : "user_id"
    languages ||--o{ ai_user_preferences : "language"
    users ||--o{ conversation_members : "user_id"
    conversations ||--o{ conversation_members : "conversation_id"
    conversation_members ||--o{ messages : "conversation_id, sender_id"
    messages ||--o{ message_translations : "message_id"
```

## Quyền và phạm vi

- Một dòng tùy chọn tối đa cho mỗi tài khoản. Chưa có dòng tương đương `enabled=false`, `share_content=false`, `language=vi`, `revision=0`. Khóa ngoại ngôn ngữ dùng mã chuẩn trong bảng `languages`. Mỗi lần lưu tăng phiên bản. Tắt AI đồng thời thu hồi chia sẻ nội dung.
- Mọi truy vấn ngữ cảnh ra ngoài dùng ID người gọi từ phiên, kiểm tra người dùng và hội thoại đang hoạt động, thành viên chưa rời, người gọi đã bật AI và người gửi đã bật AI cùng quyền chia sẻ. Loại các tin chuyển tiếp không xác minh được sự đồng ý của tác giả gốc, nội dung bị chặn hai chiều, tài khoản hoặc tác giả đã rời, tệp và media. Kiểm tra an toàn cục bộ có thể chạy mà không bật AI.
- Theo quy tắc lịch sử nhóm hiện có, thành viên mới có quyền đọc lịch sử trước khi vào nhóm. Riêng phạm vi chưa đọc loại tin trước thời điểm gia nhập hiện tại. Schema chưa có cờ ẩn, xóa hay thu hồi tin. Nếu bổ sung cần mở rộng đồng thời truy vấn nguồn và kiểm tra lại.
- Sau khi chọn bằng chứng, kiểm tra lại cả lô bằng một truy vấn theo danh sách ID, ràng buộc cùng hội thoại, cùng phiên bản cài đặt bên yêu cầu và so sánh đầy đủ các dòng, kể cả phiên bản tác giả. Không nạp tệp hoặc entity graph. Không giữ transaction khi gọi provider.
- Không lưu prompt, câu hỏi hoặc lịch sử AI trong MySQL. Cache bản dịch chuẩn tiếp tục dùng `message_translations` với khóa `(message_id,target_language)`. Dịch AI dùng cache riêng có phạm vi quyền và ngữ cảnh.

## Mốc chưa đọc

`ConversationService.detail` lấy mốc đọc của chính người dùng và tin cuối cùng từ các truy vấn hiện có. Khi có tin chưa đọc, `unreadToken` gắn với tài khoản, hội thoại, ID đầu loại trừ, ID cuối bao gồm, số chưa đọc và hạn 30 phút. Cơ chế ký dùng lại `ChatCursor` với phạm vi riêng. Việc mở chat không phát sinh truy vấn giữ mốc và không chờ AI.

Sau khi đánh dấu đã đọc, tóm tắt vẫn dùng khoảng trên. Không bao gồm tin người dùng tự gửi hoặc tin đến muộn. Nếu không truyền token thì dùng mốc hiện thời của máy chủ. Số tin đủ điều kiện có thể nhỏ hơn bộ đếm do chính sách đồng ý, media hoặc hạn mức đầu vào. Token sai không mở rộng quyền đọc.

## Truy vấn và chỉ mục

- Dùng lại `uq_message_conv_id(conversation_id,id)` và `ft_message_text(original_text) WITH PARSER ngram`. Không thêm index trùng. Các cửa sổ gần nhất lấy tối đa giới hạn cộng một để xác định cắt bớt, sau đó trả theo thứ tự thời gian.
- RAG lọc quyền trong SQL, chọn tối đa `min(128,max(24,5*K))` dòng theo điểm FULLTEXT, xếp lại theo từ khóa, cụm từ, tên người gửi, ngữ cảnh cá nhân hoặc ngày tại Asia/Ho_Chi_Minh. Câu hỏi hôm nay, hôm qua và tương đương tiếng Anh được quy về khoảng nửa mở. Nếu không có bằng chứng từ FULLTEXT, xét một cửa sổ gần nhất cùng giới hạn. Không tải toàn bộ hội thoại. Đây là tìm kiếm từ vựng với một số từ đồng nghĩa, có thể bỏ sót cách diễn đạt ít phổ biến.
- Truy vấn chính lấy một lô nguồn. Khi lô rỗng có thể truy vấn bổ sung để phân biệt mất quyền và không có dữ liệu. Các bộ lọc ít khớp vẫn có thể khiến MySQL duyệt nhiều dòng. Xem [phép đo](10-performance-report.md) trước khi thay đổi kế hoạch thực thi.
