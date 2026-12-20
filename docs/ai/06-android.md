# Android · Trợ lý trong trò chuyện

## Điểm vào

Giao diện dùng Java 11, XML và Material 3 của ứng dụng. Cả chat cá nhân lẫn nhóm dùng `ChatConversationActivity.showConversation`. Biểu tượng lấp lánh cạnh ô nhập mở trợ lý soạn tin. Biểu tượng trên thanh tiêu đề mở tóm tắt, hỏi đáp, soạn tin và quyền riêng tư. Ở chiều rộng nhỏ, thanh thao tác cuộn ngang để vẫn có thể mở thư viện và gọi điện.

| Thao tác | Phản hồi | Khi cần kiểm tra |
|---|---|---|
| Nhập bản nháp, mở trợ lý và chọn một trong mười chế độ | So sánh bản gốc với kết quả, chọn dùng, sao chép, tạo lại hoặc hủy. Snackbar cho phép hoàn tác | Nếu bản nháp thay đổi, ứng dụng từ chối ghi đè. Yêu cầu viết không mang mã hội thoại hoặc lịch sử |
| Chọn Gợi ý trả lời | Ba chip xuất hiện trên ô nhập, chạm để nối vào bản nháp. Cuộn ngang để tạo lại hoặc đóng | Tin mới làm mất hiệu lực gợi ý cũ. Không gửi tin tự động |
| Nhấn giữ văn bản | Có thể dịch thông thường, dịch AI, kiểm tra an toàn hoặc hỏi về đoạn văn bản | Cách dịch cũ giữ GET cache và chỉ POST khi 404. Chế độ AI gửi POST kèm lựa chọn cho phép dự phòng |
| Bấm banner khi có ít nhất ba tin chưa đọc, hoặc chọn Tóm tắt hội thoại | Tóm tắt chưa đọc, hôm nay, 50 hoặc 100 tin mới nhất, khoảng ngày hay nội dung liên quan đến mình | Chạm ý có dấu ↗ hoặc thẻ nguồn để tới tin gốc. Phần đầu cho biết số tin thực sự xử lý và việc cắt bớt |
| Chọn Hỏi AI về đoạn chat | Gõ câu hỏi, chọn gợi ý, đọc câu trả lời hoặc đoạn trích, xem người gửi và thời gian rồi mở nguồn | Khi thiếu bằng chứng hiển thị trạng thái không tìm thấy. Có thể hỏi tiếp, sao chép, tạo lại |
| Chọn Kiểm tra an toàn | Đánh giá bằng quy tắc trước. Có thể yêu cầu xử lý AI riêng, xem tín hiệu, khuyến nghị và mở hồ sơ để chặn người gửi | Hiển thị rõ LOCAL hoặc HYBRID bằng lời. Không mở đường dẫn hay tự chặn người khác |

## Quyền riêng tư

Mở **Hồ sơ → Cài đặt AI** để cấp hoặc thu hồi quyền tài khoản, chọn ngôn ngữ và quyết định có chia sẻ tin của mình làm ngữ cảnh hay không. Hai lựa chọn tài khoản có ý nghĩa riêng. Khi bật sử dụng AI, tác giả vẫn tự quyết định quyền dùng nội dung họ gửi. Mở **Trợ lý hội thoại → Cài đặt AI** trong mỗi phòng để cho phép ngữ cảnh, tự dịch và dịch dự phòng. Nhấn **Lưu cài đặt** để áp dụng. Thiết bị mới cần bật lại các lựa chọn theo phòng.

Máy chủ kiểm tra quyền trên mỗi yêu cầu. `assistant_options` chỉ lưu mã ngôn ngữ theo tài khoản và các cờ theo cặp tài khoản, hội thoại. Các cờ bị loại khỏi bản sao lưu Android và chuyển thiết bị. Khi tắt AI tại thiết bị, ứng dụng xóa lựa chọn tự động của mọi phòng thuộc tài khoản đó. Nếu lưu thất bại, quyền trên máy chủ có thể chưa đổi, giao diện cho phép tải lại để xác minh. Nội dung sao chép do người dùng chủ động được đánh dấu nhạy cảm cho clipboard.

## Luồng dữ liệu

```mermaid
flowchart LR
  A[Phòng cá nhân hoặc nhóm] --> B[ChatAi]
  P[Hồ sơ] --> S[ChatAiSettings]
  B --> S
  B --> W[ChatAiWriting]
  B --> H[ChatAiHistory]
  B --> T[ChatTranslation]
  S --> Q[ChatAiRequests]
  W --> Q
  H --> Q
  T --> Q
  Q --> C[ChatData và phiên hiện tại]
  C --> D[Backend /api/v1]
  H --> O[openOriginal]
```

- `ChatHistoryPage.Detail` nhận `unreadToken` và `unreadCount` trước khi cập nhật giao diện. `ChatAiState` giữ ảnh chụp đầu tiên trong ViewModel theo phiên và phòng. Việc đọc vẫn chạy qua `markVisible` và `markRead`. Khi đổi cấu hình, token mới từ lần tải sau không thay thế token ban đầu. Khoảng ngày gửi hai mốc UTC, từ đầu ngày đầu tới trước đầu ngày sau ngày cuối theo múi giờ thiết bị. Chế độ hôm nay dùng ngày Việt Nam trên máy chủ.
- `ChatAiRequests` dùng lại `ChatData`, token do phiên cung cấp và connection pool OkHttp. Hạn chờ đọc 36 giây, toàn cuộc gọi 40 giây. Bộ thực thi riêng có 2 đến 3 luồng và hàng đợi 8 tác vụ. Một yêu cầu thay thế yêu cầu trước trên cùng bề mặt. Đóng sheet hoặc rời phòng hủy cuộc gọi và tháo callback. Xoay màn hình đóng sheet và không tự gửi lại, giữ bản nháp, mốc chưa đọc và câu hỏi trong bộ nhớ khi còn phiên.
- `TranslationPolicy` nhận diện một số hệ chữ và từ quen thuộc cục bộ để đề xuất dịch. Đây là heuristic, có thể bỏ qua câu ngắn hoặc đa ngôn ngữ. Nguồn chính thức do nhà cung cấp nhận diện. Tự dịch chỉ xét tin văn bản mới từ người khác khi phòng đang mở, gom tối đa ba mã tin đang chờ, khử trùng và xử lý tuần tự theo endpoint hiện có. Khi quá tải bỏ qua phần vượt giới hạn, người dùng có thể dịch tay. Không phát sinh yêu cầu từ bind, cuộn hay tải trang cũ.
- `MessageAdapter.refreshRow` chỉ cập nhật hàng có bản dịch. Các chip có vùng riêng ngoài RecyclerView. Hành động nguồn dùng lại `openOriginal`, kéo thêm trang qua cursor của đúng phòng. Tin không còn truy cập được dùng thông báo của lịch sử hiện có.

## Xác minh

Chạy `./gradlew.bat :app:assembleDebug :app:testDebugUnitTest :app:assembleDebugAndroidTest` từ gốc. Dùng `ChatAiStateTest` kiểm tra logic bản nháp, mốc chưa đọc, hàng đợi và đề xuất dịch. `ChatAiFlowTest` dùng interceptor trên thiết bị với dữ liệu giả, miền `example.invalid` và xác minh không gửi tin. `ChatTranslationFlowTest` kiểm tra tương thích đường dịch thông thường. Các kiểm thử này không thay thế đo chất lượng nhà cung cấp thật.
