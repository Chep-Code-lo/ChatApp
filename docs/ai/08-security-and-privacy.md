# Quyền riêng tư và kiểm soát dữ liệu

## Phạm vi

- REST dùng Spring Security, `@AuthenticatedUser CurrentUser`. Tài khoản được xác định từ phiên đã xác minh. API không có quyền dựa trên tham số người dùng do Android chọn.
- Quản trị viên bật AI ở backend. Người dùng bật quyền dùng AI trên tài khoản. Độc lập với lựa chọn này, chỉ tin nhắn của tác giả đang bật AI và cho phép dùng nội dung mới đủ điều kiện vào ngữ cảnh ngoài. Android yêu cầu bật xử lý ngữ cảnh theo từng phòng, mặc định tắt trên thiết bị. Quyền từng phòng là lớp hạn chế tại UI, không phải ACL thay thế quyền server.
- Chỉ thành viên đang hoạt động được truy xuất. Chặn một trong hai chiều loại nguồn, phòng cá nhân bị chặn không dùng AI. Không lấy tệp, voice, bản chuyển tiếp hay sự kiện. Việc xem lịch sử trước khi gia nhập tuân theo API lịch sử hiện có. Riêng UNREAD loại tin trước lần vào nhóm.
- Với phân tích an toàn LOCAL, chỉ đọc tin gốc theo quyền hiện tại, không cần bật AI hay chuyển tin ra mạng ngoài. Nhánh ngữ nghĩa chỉ nhận mã trong tập hợp cho phép, không thể hạ mức cảnh báo từ luật cục bộ. Hành động chặn mở hồ sơ để người dùng quyết định.
- Dịch thường do người dùng gọi trực tiếp giữ cơ chế riêng đang có. Khi AUTO đổi sang dịch thường phải có allowStandardFallback và kiểm tra lại quyền chia sẻ. Không chuyển nhà cung cấp sau lỗi truy cập, nội dung nhạy cảm hay thu hồi consent.

## Trước, trong và sau yêu cầu

1. AiText loại tin chứa mẫu thông tin đăng nhập, khóa, OTP và chuỗi có dạng bí mật. Nháp và tin cần dịch có dấu hiệu nhạy cảm bị từ chối. Với văn bản có thể viết lại, URL, email, con số, mention và code được thay bằng nhãn rồi khôi phục trên server. Không gửi token đăng nhập hay ID tài khoản trong prompt.
2. Ngữ cảnh thay đường dẫn, email, số điện thoại phổ biến và code block bằng nhãn riêng tư. Người gửi biểu diễn bằng me hoặc u1, u2. Mã tin trong dữ liệu của model là m1, m2. Chỉ ánh xạ ngược trong tập nguồn được phép. Nội dung không tin cậy nằm trong dữ liệu JSON, tách khỏi chỉ dẫn. HTTP không chuyển hướng, không cấp công cụ, không tự truy cập URL.
3. Khi ra khỏi hàng chờ, kiểm tra lại quyền trước HTTP. Khi nhận kết quả kể cả cache, so khớp toàn bộ lô nguồn với dữ liệu hiện tại. Nếu thay đổi, không trả kết quả cũ. Đổi lựa chọn làm tăng revision. Giao dịch đọc kết thúc trước suy luận.
4. Không lưu câu hỏi, nháp, prompt hay bản tóm tắt trong lịch sử chung. Cache tạm trên từng JVM có giới hạn kích thước, TTL và khóa tách người dùng. Sau khi thu hồi, mục cũ không thể được cấp lại theo revision mới, nhưng có thể còn trong RAM đến khi hết hạn hoặc bị thay thế. Lựa chọn trên Android được loại khỏi backup. Không ghi nội dung, Authorization hoặc secret vào log nghiệp vụ.

## Giới hạn cần hiểu

Không thể thu hồi một gói tin đã đến provider hoặc nội dung người dùng đã sao chép. Bộ lọc theo mẫu không nhận biết được mọi bí mật do con người đặt và có thể bỏ sót cách viết lạ hoặc loại nhầm chuỗi số. Không nhập dữ liệu bí mật vào trợ lý. Cần chọn provider đáp ứng chính sách lưu dữ liệu của nhóm. `store=false` chỉ là yêu cầu giao thức. Kiểm tra nguồn, deadline và ID không chứng minh tính đúng ngữ nghĩa. Không dùng kết quả an toàn làm kết luận pháp lý. Nếu bổ sung E2EE phải loại luồng mã hóa khỏi AI trước khi phát hành. Không thêm giải mã vào các tác vụ này.
