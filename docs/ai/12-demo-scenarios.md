# Demo và kiểm tra thủ công

Dùng máy chủ thử, model đã được phê duyệt, Android trỏ đúng môi trường và hai tài khoản tổng hợp An, Bình. Tạo một nhóm và một đoạn chat riêng. Bật quyền AI ở cả hai tài khoản, chọn cho phép dùng tin của mình, sau đó cho phép ngữ cảnh riêng trong phòng cần thử. Có thể dùng câu ví dụ dưới đây. Không dùng dữ liệu thật, link thật, mật khẩu hay mã OTP thật.

| Bước | Thao tác | Điều cần quan sát |
|---|---|---|
| 1. Viết | An gõ “thầy ơi cho em nộp muộn một hôm được không”, mở biểu tượng cạnh ô nhập và chọn Lịch sự. Thử thêm rút gọn, bỏ emoji, dịch sang English. | Có bản gốc, xem trước, tạo lại, sao chép, sử dụng và hoàn tác. Đóng không mất nháp. Đổi nháp trước khi áp dụng phải từ chối ghi đè. |
| 2. Trả lời | Bình hỏi “Mai họp nhóm lúc 8 giờ được không?”. An chủ động mở Gợi ý trả lời. | Ba chip khác nhau, chỉ chèn khi chạm, có thể chỉnh, đóng hoặc tạo lại. Không có tin mới tự gửi. |
| 3. Dịch | Bình gửi “Can you review the backend PR today?”. Nhấn giữ, thử dịch chuẩn và AI. Chọn tiếng Việt. Bật tự dịch và gửi một câu mới. | So sánh ngữ cảnh, kiểm tra bản gốc và thu gọn. Không dịch hàng loạt khi cuộn cũ. Thử lại để kiểm chứng cache. |
| 4. Tóm tắt | An rời màn hình. Bình gửi ba tin gồm “Mình sẽ làm backend”, “Hạn nộp 25/12”, “Chốt dùng MySQL”. An mở lại phòng rồi bấm banner sau khi đã đọc. | Mốc chưa đọc ban đầu vẫn hoạt động, số lượng và các mục có nguồn. Chạm nguồn mở đúng tin, không đánh dấu chưa đọc trở lại. Thử TODAY, hai cỡ gần nhất, khoảng ngày và liên quan đến tôi. |
| 5. Hỏi đáp | Hỏi “Hạn nộp là ngày nào?”, tiếp tục bằng “Tìm lại tin nhắn nói về backend”, rồi hỏi câu không có nguồn như “Thời tiết London thế nào?”. | Kết quả có nguồn thật từ phòng, tìm kiếm có thể trả đoạn trích. Câu cuối không được trả lời bằng kiến thức ngoài chat. Dùng câu hỏi từ tin đã nhấn giữ để kiểm tra quyền theo ID. |
| 6. An toàn | Dùng dữ liệu tổng hợp “Hỗ trợ ngân hàng yêu cầu cung cấp OTP ngay lập tức”. Kiểm tra tiếp một câu mơ hồ không chứa bí mật và chọn phân tích ngữ nghĩa. | Câu đầu xử lý LOCAL, không gửi OTP. Có tín hiệu và khuyến nghị. Câu sau có thể dùng HYBRID nếu người gửi đồng ý. Không mở URL, khóa tài khoản hay gửi báo cáo tự động. |

## Phần phản biện cho giảng viên

- Tắt quyền chia sẻ của Bình, thử hỏi lại đúng câu đã cache. Giải thích vì sao không thể dùng kết quả cũ. Cho một thành viên rời nhóm trong lúc chờ và xác minh server không trả kết quả cho người đã mất quyền.
- Mở màn hình nhỏ, xoay ngang và bật chế độ tối. Đang chờ AI thì chuyển phòng hoặc quay lại. Kết quả cũ không được điền sang phòng mới.
- Tắt AI_ENABLED và tạo lại backend thử. Đăng nhập, nhắn tin, gọi, gửi tệp và dịch chuẩn vẫn dùng luồng cũ. Kiểm tra an toàn LOCAL vẫn có thể chạy.
- Trình bày [số đo MySQL](10-performance-report.md) và [HTTP giả lập](10b-provider-performance.md) tách biệt. Ví dụ và kiểm thử HTTP giả lập không chứng minh chất lượng của model thật.
