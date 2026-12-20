# Báo cáo triển khai NexaChat AI

Thay đổi tại nhánh main từ 16dfcdd. Không tự commit, push, merge, mở PR hay triển khai VPS. Backend mặc định tắt AI. Không sử dụng provider giả trong mã chạy thật. Thay đổi dành cho môi trường thử trước khi phát hành.

| Tính năng | Backend | Android | Dữ liệu | Xác minh |
|---|---|---|---|---|
| Viết | 10 mode, bảo toàn nhãn, kiểm tra đầu ra | So sánh, sao chép, áp dụng, hoàn tác | Chỉ đọc quyền | PASS local |
| Gợi ý | 3 câu khác nhau, giới hạn cửa sổ, kiểm tra mốc | Chip, tạo lại, đóng, chèn vào nháp | Tin được phép tới mốc | PASS local |
| Dịch | STANDARD, AI, AUTO, nguồn tự nhận diện, dự phòng có điều kiện | Dịch tại chỗ, gợi ý ngoại ngữ, tự dịch có giới hạn | Cache chuẩn cũ và bộ nhớ AI tách biệt | PASS local |
| Tóm tắt | Năm phạm vi, giới hạn, kiểm tra ID nguồn và deadline | Banner và sheet, xem nguồn, tạo lại | Mốc có chữ ký, tin và thành viên | PASS local |
| Hỏi đáp | ngram, lọc, xếp hạng, trích dẫn, kiểm tra lại quyền | Câu gợi ý, hỏi tiếp, nhảy đến nguồn | MySQL 8.4 FULLTEXT | PASS local |
| An toàn | Luật LOCAL kết hợp mã tín hiệu nếu được phép | Mức độ, khuyến nghị, mở hồ sơ để chặn | Văn bản được phép | PASS local |

PASS local bao gồm test độc lập hai phía. Android dùng HTTP giả lập có kiểm tra đường dẫn và payload. Test backend thực thi cả sáu đường HTTP với MySQL thật, Spring Security và provider giả tại loopback. Chưa kết nối một điện thoại thật qua Internet đến provider thật.

## Chỉ mục triển khai

- [Kiểm kê](00-current-state.md) và [kế hoạch](01-implementation-plan.md)
- [Kiến trúc](02-architecture.md), [hợp đồng REST và curl](03-api-contract.md), [migration](04-database.md)
- [Backend](05-backend.md), [Android](06-android.md), [cấu hình model](07-provider-configuration.md), [quyền riêng tư](08-security-and-privacy.md)
- [Kiểm thử](09-testing.md), [MySQL và HTTP](10-performance-report.md), [provider](10b-provider-performance.md)
- [Triển khai và rollback](11-deployment.md), [demo](12-demo-scenarios.md), [tiến độ](IMPLEMENTATION_STATUS.md)

## Quyết định và giới hạn

- Không thêm dependency, dịch vụ vector hay bảng lưu prompt. Chỉ thêm ai_user_preferences. Tính năng yêu cầu người dùng đồng ý trước khi dùng dữ liệu ngoài. Thiết lập cục bộ từng phòng giới hạn thêm quyền ở thiết bị, không đồng bộ liên thiết bị.
- Tận dụng parser ngram và JdbcClient cho truy vấn có giới hạn, CurrentUser, ApiException, ChatCursor, ngôn ngữ và TranslationService. Android dùng ChatData và OkHttp có sẵn, dùng lớp điều phối riêng và cập nhật một hàng. Không tự gửi câu trả lời hoặc đưa lịch sử AI vào chat.
- Tự dịch gom tối đa ba ID chờ rồi xử lý tuần tự theo endpoint dịch một tin, không gọi khi bind hay cuộn danh sách. Đây là hàng đợi tại máy, chưa có một request LLM gộp nhiều bản dịch. Phát hiện ngoại ngữ trên máy là heuristic. Khi cùng ngôn ngữ, nhánh AI giữ bản gốc sau khi model trả mã nguồn.
- Cache, giới hạn và quota lưu trong JVM, không cộng gộp giữa nhiều backend. Cần tính lại nếu nhân bản. Tác vụ hỏi đáp tìm theo từ khóa, chưa có embedding. Tóm tắt cắt bớt cửa sổ dài thay vì gọi nhiều lượt.
- NOT_RUN với provider thật do chưa có cấu hình thử, gồm chất lượng dịch, độ bám nguồn, token và chi phí thật, phát hiện lừa đảo tiếng lóng, SLA qua mạng và dữ liệu production. Không thể bảo đảm lọc mọi bí mật hoặc xác minh mọi diễn giải bằng kiểm tra cú pháp và ID. Cần kiểm tra kết quả trước khi sử dụng.
- Không thay đổi server thật, không chạy migration thật. Khi triển khai cần áp dụng SQL tăng dần và cấp cấu hình thử trước khi mở cờ AI.

## Gợi ý tách commit

1. `feat(ai): add opt-in model provider, admission limits and scoped cache`
2. `feat(ai): gate MySQL context by consent and sign unread ranges`
3. `feat(ai): implement writing, replies, grounded summary, chat search and safety`
4. `feat(translation): support contextual and consented fallback modes`
5. `feat(android): integrate chat assistant, source navigation and privacy controls`
6. `test(ai): cover authenticated workflows, concurrency and Android regressions`
7. `docs(ai): document configuration, benchmarks, rollout and demo`

## Kết quả xác minh cuối

| Hạng mục | Kết quả |
|---|---|
| Backend clean verify với MySQL 8.4 và công cụ media | PASS 418, SKIPPED 1 benchmark chạy riêng, 0 lỗi |
| OtpFlowIT và SessionLifecycleIT trên schema riêng | PASS cả hai |
| Android assembleDebug, assembleDebugAndroidTest | PASS |
| Android JVM | PASS 176/176 |
| Android connectedDebugAndroidTest API 37 | PASS 317/317 gồm 6 kiểm thử AI. Đã kiểm tra 6 ca AI ở chế độ tối riêng |
| Android lintDebug | PASS 0 lỗi, 359 cảnh báo toàn dự án |
| Docker Compose config, XML 10 bộ ngôn ngữ và git diff --check | PASS |
| SQL ở 100.000 tin, một yêu cầu đồng thời | p95 cửa sổ ngắn 3,664 ms, tóm tắt 2,932 ms, RAG 8,813 ms. Chỉ tính truy xuất |
| Độ bao phủ truy xuất trên bộ câu hỏi nhỏ | Recall@5 bằng 1,00 cho 9 câu có nguồn và 2/2 câu thiếu dữ liệu trả danh sách rỗng |
| Provider HTTP giả lập | 1.080 lượt, 400 lần gọi HTTP, 0 lỗi |
| HTTP tóm tắt đã làm nóng, có bearer và MySQL | 36/36 trúng cache, không gọi thêm model |

### Tệp tạo mới (61)

- [`backend/src/main/java/com/example/chatapp/ai/config/AiProperties.java`](../../backend/src/main/java/com/example/chatapp/ai/config/AiProperties.java)
- [`backend/src/main/java/com/example/chatapp/ai/controller/AiController.java`](../../backend/src/main/java/com/example/chatapp/ai/controller/AiController.java)
- [`backend/src/main/java/com/example/chatapp/ai/dto/AiDto.java`](../../backend/src/main/java/com/example/chatapp/ai/dto/AiDto.java)
- [`backend/src/main/java/com/example/chatapp/ai/provider/AiHttpClient.java`](../../backend/src/main/java/com/example/chatapp/ai/provider/AiHttpClient.java)
- [`backend/src/main/java/com/example/chatapp/ai/provider/AiProvider.java`](../../backend/src/main/java/com/example/chatapp/ai/provider/AiProvider.java)
- [`backend/src/main/java/com/example/chatapp/ai/provider/AiQuota.java`](../../backend/src/main/java/com/example/chatapp/ai/provider/AiQuota.java)
- [`backend/src/main/java/com/example/chatapp/ai/provider/OpenAiCompatibleProvider.java`](../../backend/src/main/java/com/example/chatapp/ai/provider/OpenAiCompatibleProvider.java)
- [`backend/src/main/java/com/example/chatapp/ai/repository/AiContextRepository.java`](../../backend/src/main/java/com/example/chatapp/ai/repository/AiContextRepository.java)
- [`backend/src/main/java/com/example/chatapp/ai/repository/ChatSearch.java`](../../backend/src/main/java/com/example/chatapp/ai/repository/ChatSearch.java)
- [`backend/src/main/java/com/example/chatapp/ai/service/AiEvidence.java`](../../backend/src/main/java/com/example/chatapp/ai/service/AiEvidence.java)
- [`backend/src/main/java/com/example/chatapp/ai/service/AiService.java`](../../backend/src/main/java/com/example/chatapp/ai/service/AiService.java)
- [`backend/src/main/java/com/example/chatapp/ai/service/AiText.java`](../../backend/src/main/java/com/example/chatapp/ai/service/AiText.java)
- [`backend/src/main/java/com/example/chatapp/ai/service/ScamSignals.java`](../../backend/src/main/java/com/example/chatapp/ai/service/ScamSignals.java)
- [`backend/src/test/java/com/example/chatapp/ai/AiWorkflowMySqlTest.java`](../../backend/src/test/java/com/example/chatapp/ai/AiWorkflowMySqlTest.java)
- [`backend/src/test/java/com/example/chatapp/ai/provider/AiProviderBenchmark.java`](../../backend/src/test/java/com/example/chatapp/ai/provider/AiProviderBenchmark.java)
- [`backend/src/test/java/com/example/chatapp/ai/provider/OpenAiCompatibleProviderTest.java`](../../backend/src/test/java/com/example/chatapp/ai/provider/OpenAiCompatibleProviderTest.java)
- [`backend/src/test/java/com/example/chatapp/ai/repository/AiContextMySqlTest.java`](../../backend/src/test/java/com/example/chatapp/ai/repository/AiContextMySqlTest.java)
- [`backend/src/test/java/com/example/chatapp/ai/repository/ChatSearchTest.java`](../../backend/src/test/java/com/example/chatapp/ai/repository/ChatSearchTest.java)
- [`backend/src/test/java/com/example/chatapp/ai/repository/ContextBenchmark.java`](../../backend/src/test/java/com/example/chatapp/ai/repository/ContextBenchmark.java)
- [`backend/src/test/java/com/example/chatapp/ai/service/AiServiceTest.java`](../../backend/src/test/java/com/example/chatapp/ai/service/AiServiceTest.java)
- [`database/migrations/20261221_ai_preferences.sql`](../../database/migrations/20261221_ai_preferences.sql)
- [`docs/ai/00-current-state.md`](../../docs/ai/00-current-state.md)
- [`docs/ai/01-implementation-plan.md`](../../docs/ai/01-implementation-plan.md)
- [`docs/ai/02-architecture.md`](../../docs/ai/02-architecture.md)
- [`docs/ai/03-api-contract.md`](../../docs/ai/03-api-contract.md)
- [`docs/ai/04-database.md`](../../docs/ai/04-database.md)
- [`docs/ai/05-backend.md`](../../docs/ai/05-backend.md)
- [`docs/ai/06-android.md`](../../docs/ai/06-android.md)
- [`docs/ai/07-provider-configuration.md`](../../docs/ai/07-provider-configuration.md)
- [`docs/ai/08-security-and-privacy.md`](../../docs/ai/08-security-and-privacy.md)
- [`docs/ai/09-testing.md`](../../docs/ai/09-testing.md)
- [`docs/ai/10-performance-report.md`](../../docs/ai/10-performance-report.md)
- [`docs/ai/10b-provider-performance.md`](../../docs/ai/10b-provider-performance.md)
- [`docs/ai/11-deployment.md`](../../docs/ai/11-deployment.md)
- [`docs/ai/12-demo-scenarios.md`](../../docs/ai/12-demo-scenarios.md)
- [`docs/ai/13-final-report.md`](../../docs/ai/13-final-report.md)
- [`docs/ai/IMPLEMENTATION_STATUS.md`](../../docs/ai/IMPLEMENTATION_STATUS.md)
- [`mobile/app/src/androidTest/java/com/example/chatapp/chat/ChatAiFlowTest.java`](../../mobile/app/src/androidTest/java/com/example/chatapp/chat/ChatAiFlowTest.java)
- [`mobile/app/src/main/java/com/example/chatapp/chat/ChatAi.java`](../../mobile/app/src/main/java/com/example/chatapp/chat/ChatAi.java)
- [`mobile/app/src/main/java/com/example/chatapp/chat/ChatAiHistory.java`](../../mobile/app/src/main/java/com/example/chatapp/chat/ChatAiHistory.java)
- [`mobile/app/src/main/java/com/example/chatapp/chat/ChatAiRequests.java`](../../mobile/app/src/main/java/com/example/chatapp/chat/ChatAiRequests.java)
- [`mobile/app/src/main/java/com/example/chatapp/chat/ChatAiSettings.java`](../../mobile/app/src/main/java/com/example/chatapp/chat/ChatAiSettings.java)
- [`mobile/app/src/main/java/com/example/chatapp/chat/ChatAiSheet.java`](../../mobile/app/src/main/java/com/example/chatapp/chat/ChatAiSheet.java)
- [`mobile/app/src/main/java/com/example/chatapp/chat/ChatAiState.java`](../../mobile/app/src/main/java/com/example/chatapp/chat/ChatAiState.java)
- [`mobile/app/src/main/java/com/example/chatapp/chat/ChatAiWriting.java`](../../mobile/app/src/main/java/com/example/chatapp/chat/ChatAiWriting.java)
- [`mobile/app/src/main/res/drawable/ai_sparkles.xml`](../../mobile/app/src/main/res/drawable/ai_sparkles.xml)
- [`mobile/app/src/main/res/layout/chat_ai_action.xml`](../../mobile/app/src/main/res/layout/chat_ai_action.xml)
- [`mobile/app/src/main/res/layout/chat_ai_edits.xml`](../../mobile/app/src/main/res/layout/chat_ai_edits.xml)
- [`mobile/app/src/main/res/layout/chat_ai_sheet.xml`](../../mobile/app/src/main/res/layout/chat_ai_sheet.xml)
- [`mobile/app/src/main/res/layout/chat_ai_strip.xml`](../../mobile/app/src/main/res/layout/chat_ai_strip.xml)
- [`mobile/app/src/main/res/values-b+zh+Hans/chat_ai.xml`](../../mobile/app/src/main/res/values-b+zh+Hans/chat_ai.xml)
- [`mobile/app/src/main/res/values-b+zh+Hant/chat_ai.xml`](../../mobile/app/src/main/res/values-b+zh+Hant/chat_ai.xml)
- [`mobile/app/src/main/res/values-de/chat_ai.xml`](../../mobile/app/src/main/res/values-de/chat_ai.xml)
- [`mobile/app/src/main/res/values-en/chat_ai.xml`](../../mobile/app/src/main/res/values-en/chat_ai.xml)
- [`mobile/app/src/main/res/values-es/chat_ai.xml`](../../mobile/app/src/main/res/values-es/chat_ai.xml)
- [`mobile/app/src/main/res/values-fr/chat_ai.xml`](../../mobile/app/src/main/res/values-fr/chat_ai.xml)
- [`mobile/app/src/main/res/values-ja/chat_ai.xml`](../../mobile/app/src/main/res/values-ja/chat_ai.xml)
- [`mobile/app/src/main/res/values-ko/chat_ai.xml`](../../mobile/app/src/main/res/values-ko/chat_ai.xml)
- [`mobile/app/src/main/res/values-th/chat_ai.xml`](../../mobile/app/src/main/res/values-th/chat_ai.xml)
- [`mobile/app/src/main/res/values/chat_ai.xml`](../../mobile/app/src/main/res/values/chat_ai.xml)
- [`mobile/app/src/test/java/com/example/chatapp/chat/ChatAiStateTest.java`](../../mobile/app/src/test/java/com/example/chatapp/chat/ChatAiStateTest.java)

### Tệp chỉnh sửa (31)

- [`.env.example`](../../.env.example)
- [`README.md`](../../README.md)
- [`backend/src/main/java/com/example/chatapp/chat/dto/ConversationDto.java`](../../backend/src/main/java/com/example/chatapp/chat/dto/ConversationDto.java)
- [`backend/src/main/java/com/example/chatapp/chat/service/ChatCursor.java`](../../backend/src/main/java/com/example/chatapp/chat/service/ChatCursor.java)
- [`backend/src/main/java/com/example/chatapp/chat/service/ConversationService.java`](../../backend/src/main/java/com/example/chatapp/chat/service/ConversationService.java)
- [`backend/src/main/java/com/example/chatapp/common/exception/GlobalExceptionHandler.java`](../../backend/src/main/java/com/example/chatapp/common/exception/GlobalExceptionHandler.java)
- [`backend/src/main/java/com/example/chatapp/config/RequestLimits.java`](../../backend/src/main/java/com/example/chatapp/config/RequestLimits.java)
- [`backend/src/main/java/com/example/chatapp/translation/controller/TranslationController.java`](../../backend/src/main/java/com/example/chatapp/translation/controller/TranslationController.java)
- [`backend/src/main/java/com/example/chatapp/translation/dto/TranslationDto.java`](../../backend/src/main/java/com/example/chatapp/translation/dto/TranslationDto.java)
- [`backend/src/main/java/com/example/chatapp/translation/service/TranslationService.java`](../../backend/src/main/java/com/example/chatapp/translation/service/TranslationService.java)
- [`backend/src/main/resources/application.properties`](../../backend/src/main/resources/application.properties)
- [`database/schema.sql`](../../database/schema.sql)
- [`docker-compose.yml`](../../docker-compose.yml)
- [`mobile/app/src/androidTest/java/com/example/chatapp/chat/ChatGalleryFlowTest.java`](../../mobile/app/src/androidTest/java/com/example/chatapp/chat/ChatGalleryFlowTest.java)
- [`mobile/app/src/androidTest/java/com/example/chatapp/chat/ChatSearchFlowTest.java`](../../mobile/app/src/androidTest/java/com/example/chatapp/chat/ChatSearchFlowTest.java)
- [`mobile/app/src/androidTest/java/com/example/chatapp/chat/ChatVoiceRotationTest.java`](../../mobile/app/src/androidTest/java/com/example/chatapp/chat/ChatVoiceRotationTest.java)
- [`mobile/app/src/androidTest/java/com/example/chatapp/chat/GroupIntegrationTest.java`](../../mobile/app/src/androidTest/java/com/example/chatapp/chat/GroupIntegrationTest.java)
- [`mobile/app/src/androidTest/java/com/example/chatapp/core/SessionAccessTest.java`](../../mobile/app/src/androidTest/java/com/example/chatapp/core/SessionAccessTest.java)
- [`mobile/app/src/main/java/com/example/chatapp/auth/ProfileActivity.java`](../../mobile/app/src/main/java/com/example/chatapp/auth/ProfileActivity.java)
- [`mobile/app/src/main/java/com/example/chatapp/chat/ChatConversationActivity.java`](../../mobile/app/src/main/java/com/example/chatapp/chat/ChatConversationActivity.java)
- [`mobile/app/src/main/java/com/example/chatapp/chat/ChatData.java`](../../mobile/app/src/main/java/com/example/chatapp/chat/ChatData.java)
- [`mobile/app/src/main/java/com/example/chatapp/chat/ChatHistoryPage.java`](../../mobile/app/src/main/java/com/example/chatapp/chat/ChatHistoryPage.java)
- [`mobile/app/src/main/java/com/example/chatapp/chat/ChatTranslation.java`](../../mobile/app/src/main/java/com/example/chatapp/chat/ChatTranslation.java)
- [`mobile/app/src/main/java/com/example/chatapp/chat/MessageAdapter.java`](../../mobile/app/src/main/java/com/example/chatapp/chat/MessageAdapter.java)
- [`mobile/app/src/main/java/com/example/chatapp/chat/MessageRow.java`](../../mobile/app/src/main/java/com/example/chatapp/chat/MessageRow.java)
- [`mobile/app/src/main/java/com/example/chatapp/translation/TranslationPolicy.java`](../../mobile/app/src/main/java/com/example/chatapp/translation/TranslationPolicy.java)
- [`mobile/app/src/main/res/layout/auth_activity_profile.xml`](../../mobile/app/src/main/res/layout/auth_activity_profile.xml)
- [`mobile/app/src/main/res/layout/chat_activity_conversation.xml`](../../mobile/app/src/main/res/layout/chat_activity_conversation.xml)
- [`mobile/app/src/main/res/layout/chat_composer.xml`](../../mobile/app/src/main/res/layout/chat_composer.xml)
- [`mobile/app/src/main/res/xml/backup_rules.xml`](../../mobile/app/src/main/res/xml/backup_rules.xml)
- [`mobile/app/src/main/res/xml/data_extraction_rules.xml`](../../mobile/app/src/main/res/xml/data_extraction_rules.xml)
