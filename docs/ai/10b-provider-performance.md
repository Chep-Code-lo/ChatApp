# Đo lớp provider bằng HTTP loopback

Ngày chạy 20/12/2026. Windows, JDK 21.0.8, Maven 3.9.11, một JVM kiểm thử. Chạy từ thư mục `backend` bằng `mvn -B -ntp -Dtest=AiProviderBenchmark test`. Lần đo dùng bản sao độc lập gồm provider, cấu hình, `ApiException`, kiểm thử và POM của dự án. Không chạm cơ sở dữ liệu hay dịch vụ ngoài.

`AiProviderBenchmark` gọi trực tiếp `AiProvider.call` cho tác vụ viết lại. HTTP server loopback đọc JSON, chờ 20 ms bằng `Thread.sleep` rồi trả JSON tổng hợp. Số đo thời gian máy chủ giả lập gồm thời gian đọc và chờ thực tế, không gồm ghi trả body. Mỗi đợt khởi chạy cùng lúc N client qua barrier. Sau 10 yêu cầu làm nóng, chạy 10 đợt mỗi kịch bản ở mỗi mức đồng thời. Giữ mặc định 4 lượt song song, 16 chỗ chờ, TTL 300 giây, 1000 kết quả. Tăng riêng hạn mức phút và ngày lên 1000 lượt trong test. Các mẫu đều cùng một tài khoản thử.

- **Khác** dùng nội dung khác nhau, chưa cache.
- **Cache** chạy lại những nội dung vừa đo ở dòng Khác tương ứng.
- **Trùng** dùng cùng một yêu cầu trong mỗi đợt, đổi nội dung giữa các đợt. Các yêu cầu còn lại dùng chung kết quả đang xử lý hoặc đọc cache vừa hoàn tất.

Thời gian tính bằng mili giây, dùng phân vị thứ hạng gần nhất. Cột lớp provider bao gồm tạo JSON, kiểm tra hạn mức, chờ lượt, HTTP nếu có, phân tích kết quả và kiểm tra đầu ra. Tốc độ tính theo tổng thời gian chạy các đợt gồm đồng bộ client. Cột gọi đếm số yêu cầu thật đến HTTP server giả lập.

| Kịch bản | N | Mẫu | Lớp provider p50 / p95 | Máy chủ giả lập p50 / p95 | Yêu cầu/giây | Gọi | Dùng lại | Đồng thời tối đa ở máy chủ |
| --- | ---: | ---: | ---: | ---: | ---: | ---: | ---: | ---: |
| Khác | 1 | 10 | 30.569 / 42.682 | 25.242 / 31.918 | 30.5 | 10 | 0 | 1 |
| Cache | 1 | 10 | 1.098 / 2.356 | — | 288.8 | 0 | 10 | 0 |
| Trùng | 1 | 10 | 31.160 / 61.905 | 24.293 / 39.654 | 27.2 | 10 | 0 | 1 |
| Khác | 5 | 50 | 30.781 / 62.450 | 26.759 / 28.539 | 80.7 | 50 | 0 | 4 |
| Cache | 5 | 50 | 0.449 / 2.107 | — | 3039.6 | 0 | 50 | 0 |
| Trùng | 5 | 50 | 30.788 / 39.670 | 26.340 / 35.139 | 156.8 | 10 | 40 | 1 |
| Khác | 10 | 100 | 60.636 / 92.682 | 27.993 / 29.198 | 107.8 | 100 | 0 | 4 |
| Cache | 10 | 100 | 0.137 / 0.224 | — | 16655.8 | 0 | 100 | 0 |
| Trùng | 10 | 100 | 30.905 / 38.471 | 27.920 / 35.274 | 307.2 | 10 | 90 | 1 |
| Khác | 20 | 200 | 92.777 / 155.637 | 28.735 / 29.890 | 128.0 | 200 | 0 | 4 |
| Cache | 20 | 200 | 0.090 / 0.154 | — | 22724.7 | 0 | 200 | 0 |
| Trùng | 20 | 200 | 30.365 / 31.394 | 28.155 / 29.367 | 645.7 | 10 | 190 | 1 |

## Diễn giải

- Tổng 1080 lượt đo, 400 lần HTTP, 0 lỗi. Loại 10 lần làm nóng khỏi số liệu. Toàn bộ 360 lượt lặp lại ở kịch bản Cache đều trúng. 360 lượt ở kịch bản Trùng tạo 40 cuộc gọi và dùng lại 320 kết quả. Kiểm thử đơn vị lấy thêm trường hợp quá tải với một chỗ chờ.
- Khi 20 yêu cầu khác nhau đến cùng lúc, thời gian chờ lượt góp phần làm p95 tăng. Cần đo lại với độ trễ thật và thời gian chờ của Android trước khi thay đổi giới hạn.
- JVM đo 37–65 MiB heap đang dùng và 31–44 thread tại cuối từng kịch bản. Giá trị bao gồm JUnit, server giả và executor client. Đây là ảnh chụp thời điểm, không dùng để suy ra bộ nhớ đỉnh hay mức sử dụng riêng của provider.
- Không có truy vấn SQL trong lớp provider. Thử nghiệm không bao gồm controller, database, quyền truy cập hay thiết bị. Chưa đo CPU hoặc connection pool ở đây. Mock trả `usage.total_tokens=9` để kiểm thử đường cập nhật hạn mức. Chi phí, token, chất lượng và độ trễ của model thật chưa được đo.
