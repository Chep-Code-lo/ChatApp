# Kế hoạch triển khai

1. Thêm ai/config, ai/provider và giới hạn dùng chung. Giữ API mặc định tắt, cấu hình ở application.properties, .env.example và Compose. Dùng resolver, handler hiện tại và hạn mức theo người gọi.
2. Tạo ai/repository/AiContextRepository và bảng lựa chọn riêng tư. Chỉ lấy văn bản được phép theo conversation, loại tin bị chặn, kiểm tra lại phiên bản quyền và nguồn khi trả. Giữ phạm vi chưa đọc từ ConversationDto.Detail qua ConversationService trước khi markRead.
3. Thêm ai/controller, ai/dto và ai/service. Viết lại chỉ gửi nháp. Gợi ý dùng cửa sổ ngắn. Mở rộng TranslationDto và TranslationController, bảo toàn đường dịch cũ. Tóm tắt và hỏi đáp dùng nguồn đã xác minh. Phân tích an toàn cục bộ trước, chỉ gửi khi đồng ý.
4. Dùng một coordinator Android trong chat, giữ ChatData, ChatTranslation và adapter hiện hữu. Tách thao tác AI khỏi worker chat. Thêm XML, tài nguyên VI/EN và kiểm thử trạng thái nháp, màn hình và nguồn.
5. Chạy Maven, Gradle, lint, kiểm thử MySQL tạm, benchmark và emulator khi có thể. Kiểm tra cache sau đổi quyền, lỗi provider, đồng thời, nhóm và 1–1. Đối chiếu API, hoàn thiện tài liệu vận hành và rollback.

Rủi ro lớn nhất là hiển thị nội dung khi quyền đã đổi, làm mất mốc chưa đọc hoặc nháp, gây nghẽn giao dịch chat, dùng nhầm cache dịch và tính phí khi tự gọi lại. Không đổi đường gửi tin, schema cũ hay dữ liệu thật. Mọi nâng cấp SQL chạy bằng migration riêng trên môi trường thử.
