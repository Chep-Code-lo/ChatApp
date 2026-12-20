# Tiến độ NexaChat AI

- [x] P0 kiểm kê tại 16dfcdd. Maven 307 đạt, 53 bỏ qua. Gradle build, test và lint đạt.
- [x] P1 cấu hình, provider, quyền, quota và bảng tùy chọn
- [x] P2–P7 viết, trả lời, dịch, tóm tắt, hỏi đáp và an toàn
- [x] P8 Android và quyền riêng tư
- [x] P9 kiểm thử, hiệu năng, hồi quy
- [x] P10 tài liệu và rà diff

Đã nối các package ai/config, provider, repository, service và Android chat. Hợp đồng dưới /api/v1. Không gọi dịch vụ thật hay triển khai VPS. Chưa có kết quả LLM thật. Các kết quả cuối ghi bên dưới.

## Kiểm tra giữa đợt

- P1–P7 đã có mã backend cho sáu luồng. P8 đã tích hợp Android. Controller mở rộng TranslationDto.Request, dùng TranslationService cũ cho STANDARD. Thêm kiểm tra bằng phiên bản quyền trước khi gửi và sau khi nhận.
- Đã sửa lỗi tương thích của hai kiểm thử POST dịch cũ khi thiếu boolean tùy chọn trong Jackson 3. Chạy lại 33 test chọn lọc, 29 đạt và 4 bỏ qua vì chưa truyền URL MySQL cho lần này.
- P9 provider mock, SQL local và EXPLAIN đang có kết quả trong 10 và 10b. Đã tiếp tục kiểm thử HTTP đầy đủ, build Android và rà quyền sau khi thu hồi.

## Xác minh tích hợp

- Maven clean verify trong bản sao nguồn 16dfcdd kèm diff, bật MySQL và media, đạt 418/419. Benchmark SQL chạy riêng. OtpFlowIT và SessionLifecycleIT đạt trên hai schema mới độc lập. Kiểm thử HTTP qua Spring, bearer, provider loopback, MySQL và thu hồi quyền giữa yêu cầu đạt.
- Sáu kiểm thử Android AI ở chế độ tối đạt. Đã chạy lại sáu ca lỗi trên APK gốc để xác nhận sử dụng giao thức hoặc UI cũ. Đã chỉnh fixture trong ChatGalleryFlowTest, ChatSearchFlowTest, ChatVoiceRotationTest, GroupIntegrationTest. Đã chạy lại hồi quy đầy đủ.
- Đã bổ sung 8 bản dịch ngoài VI/EN sau khi lint chỉ ra 91 chuỗi thiếu. Rà XML có 93 resource AI riêng biệt ở mỗi bộ ngôn ngữ. Lint đã đạt.
- Provider thật chưa chạy vì không có cấu hình dành cho thử nghiệm. Không sử dụng production.

## P10 hoàn tất tại local

- Backend 418 đạt, 1 benchmark opt-in bỏ qua trong lượt verify. Benchmark đó và 2 bộ IT xác thực đã chạy riêng thành công. HTTP cache qua Spring + MySQL đạt 36/36, không gọi thêm provider.
- Android 176/176 JVM và 317/317 trên AVD API 37, bao gồm ChatAiFlowTest 6/6. Xác minh UI tối riêng. Lint 0 lỗi và 359 cảnh báo toàn dự án. Đã đồng bộ fixture SessionAccessTest với màn hình chào mừng và xử lý khôi phục cuộc gọi ở GroupIntegrationTest.
- Docker Compose config và git diff --check đạt. Không chỉnh .env, target hoặc tệp IDE. [Báo cáo và danh sách tệp](13-final-report.md).
- NOT_RUN với provider thật, điện thoại thật và production. Bước tiếp theo khi có cấu hình thử là đánh giá model trên dữ liệu đã được cho phép theo kịch bản demo. Không có commit hay triển khai tự động.
