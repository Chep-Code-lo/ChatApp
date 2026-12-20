# Hiệu suất truy xuất ngữ cảnh

## Môi trường và cách tái lập

Đo trên máy Windows chạy JDK 21 và MySQL 8.4.10 trong Docker cục bộ, `ngram_token_size=2`. HikariCP tối đa 8 kết nối. Bộ kiểm thử tạo dữ liệu tổng hợp, chỉ chạy trên schema thử nghiệm dùng một lần đã nhập `database/schema.sql`. Dùng tài khoản thử nghiệm riêng.

```powershell
Set-Location backend
$env:AI_TEST_DB_URL='jdbc:mysql://127.0.0.1:33941/chat_app?connectionTimeZone=UTC&rewriteBatchedStatements=true'
$env:AI_TEST_DB_USER='ai_test'
$env:AI_TEST_DB_PASSWORD='<test-only>'
$env:AI_TEST_BENCHMARK='true'
mvn -B -ntp '-Dtest=AiContextMySqlTest,ChatSearchTest' test
```

Không chạy các lệnh trên với dữ liệu thật. `AiContextMySqlTest` tạo nhóm riêng cho mỗi quy mô và thêm tổng cộng 111.110 tin để đo. Từ khóa *Deadline đồ án* có mặt mỗi 997 dòng. Với mỗi loại truy vấn có một lần làm nóng, 40 lần đo. Các đợt đồng thời dùng rào đồng bộ giữa các luồng. Percentile lấy theo thứ hạng gần nhất, gồm chờ pool, I/O, ánh xạ JDBC và xếp hạng Java khi có. Không gồm client, bảo mật HTTP, kiểm tra lại sau gọi provider hay độ trễ AI. Xem thêm [đo lớp provider](10b-provider-performance.md).

- `recent` lấy 8 tin gần nhất, `summary` lấy 50, có đọc thêm một dòng để phát hiện vượt giới hạn.
- `rag` dùng câu hỏi “Deadline đồ án ngày nào?”, 50 ứng viên và K bằng 10.
- Cột SQL là số truy vấn đọc ghi nhận bằng NamedParameterJdbcTemplate trong 40 lần gọi. Pool là số kết nối bận lớn nhất được lấy mẫu ngay sau khi từng lần gọi hoàn tất. Heap là giá trị used heap JVM sau loạt, chịu tác động của GC và các kiểm thử khác. Không dùng chúng làm đỉnh sử dụng hoặc ước tính bộ nhớ riêng cho một request.

## Kết quả đo

| Số tin | Truy vấn | Đồng thời | p50 ms | p95 ms | SQL | Pool | Heap MiB |
|---:|---|---:|---:|---:|---:|---:|---:|
| 10 | recent | 1 | 3.549 | 4.353 | 40 | 0 | 65 |
| 10 | summary | 1 | 4.032 | 4.946 | 40 | 0 | 66 |
| 10 | rag | 1 | 4.297 | 5.255 | 40 | 0 | 69 |
| 100 | recent | 1 | 2.697 | 3.769 | 40 | 0 | 72 |
| 100 | summary | 1 | 3.237 | 4.171 | 40 | 0 | 74 |
| 100 | rag | 1 | 4.007 | 4.553 | 40 | 0 | 22 |
| 1000 | recent | 1 | 3.623 | 5.208 | 40 | 0 | 23 |
| 1000 | summary | 1 | 3.611 | 4.091 | 40 | 0 | 26 |
| 1000 | rag | 1 | 4.535 | 5.403 | 40 | 0 | 28 |
| 10000 | recent | 1 | 2.458 | 3.527 | 40 | 0 | 29 |
| 10000 | summary | 1 | 3.559 | 4.377 | 40 | 0 | 32 |
| 10000 | rag | 1 | 5.442 | 8.481 | 40 | 0 | 35 |
| 100000 | recent | 1 | 2.258 | 3.664 | 40 | 0 | 38 |
| 100000 | summary | 1 | 2.263 | 2.932 | 40 | 0 | 40 |
| 100000 | rag | 1 | 6.722 | 8.813 | 40 | 0 | 49 |
| 100000 | rag | 5 | 7.527 | 15.537 | 40 | 4 | 58 |
| 100000 | rag | 10 | 10.582 | 23.936 | 40 | 8 | 28 |
| 100000 | rag | 20 | 14.973 | 30.190 | 40 | 8 | 37 |

Cả 720 lượt truy vấn trên đều trả dữ liệu. Không phát sinh request AI hoặc chi phí token trong benchmark này. Một truy vấn mỗi lượt chỉ áp dụng cho trường hợp có kết quả trong bảng trên. Câu hỏi không có kết quả có thể cần cả bước tìm bổ sung và kiểm tra quyền.

## EXPLAIN ANALYZE và điều chỉnh

Với 100.000 tin, lần chạy đầu MySQL chọn `fk_message_sender`, trung bình 50.000 dòng mỗi vòng lặp qua hai thành viên. Thời gian p95 ban đầu của recent là 274,566 ms và summary là 326,418 ms. Sau khi dùng `JOIN_PREFIX(m)` và `FORCE INDEX (uq_message_conv_id)` cho các cửa sổ sắp xếp theo ID, MySQL duyệt ngược lần lượt 9 và 51 dòng trong dữ liệu này. Thời gian của nút LIMIT trên MySQL lần lượt 0,135 ms và 0,153 ms. Truy vấn RAG vẫn dùng `ft_message_text`, duyệt 130 kết quả toàn chỉ mục trước khi lọc và lấy 50 ứng viên, nút LIMIT đạt 1,19 ms. Kế hoạch có thể khác với phân bố thật. Khi phần lớn tác giả không đồng ý, tin có nhiều media hoặc từ khóa rất phổ biến, số dòng phải duyệt có thể cao hơn đáng kể. Chưa đo những phân bố này.

## Đánh giá truy xuất

`bilingualRetrieval` trong [AiContextMySqlTest](../../backend/src/test/java/com/example/chatapp/ai/repository/AiContextMySqlTest.java) dùng 7 tin trong nhóm, một bản ghi gây nhiễu thuộc nhóm khác và 11 câu hỏi tiếng Việt, tiếng Anh. Có câu hỏi chính xác, hỏi lại bằng từ đồng nghĩa, về hôm qua, người phụ trách, câu hỏi tổng hợp nhiều nguồn và hai câu không có đáp án. Tất cả 9 câu có bằng chứng đều trả đủ ID kỳ vọng trong top 5 (Recall@5 trung bình 1,00 trên bộ nhỏ này). Cả hai câu không có đáp án đều trả danh sách rỗng. Không có ID nguồn từ nhóm khác.

Kết quả trên đánh giá toàn bộ bộ truy xuất, gồm cả tìm gần nhất khi ngram bỏ sót. Không suy ra chất lượng riêng của ngram, precision của LLM hay khả năng lập luận từ bộ dữ liệu nhỏ. Chất lượng câu trả lời và tính bám nguồn với provider thật chưa đo.

## Tóm tắt qua HTTP với xác thực và cache

Đặt `AI_HTTP_BENCHMARK=true` và các biến MySQL thử ở [hướng dẫn kiểm thử](09-testing.md) rồi chạy `mvn -B -ntp -Dtest=AiWorkflowMySqlTest test`. Đo bằng HttpClient loopback, Spring Security, Spring Boot và MySQL 8.4. Một bản tóm tắt chưa đọc từ một tin của tài khoản tổng hợp đã được tạo qua provider thử trước khi đo. Mỗi mức có một đợt đồng bộ bằng CyclicBarrier. Đồng hồ đếm từ khi gửi HTTP tại client đến sau khi đọc và parse JSON.

| Đồng thời | Số mẫu | p50 ms | p95 ms | Cache hit | Lượt gọi thêm đến provider |
|---:|---:|---:|---:|---:|---:|
| 1 | 1 | 73,022 | 73,022 | 1 | 0 |
| 5 | 5 | 92,579 | 100,893 | 5 | 0 |
| 10 | 10 | 60,807 | 68,184 | 10 | 0 |
| 20 | 20 | 185,456 | 216,823 | 20 | 0 |

Tổng 36/36 lần HTTP trả đúng tài khoản và số tin kỳ vọng, không phát sinh lần gọi model mới. Mỗi đợt nhỏ nên các phân vị chỉ dùng kiểm tra hành vi, không dùng làm SLA. Máy đồng thời chạy kiểm thử Android. Không cộng thời gian bảng này vào bảng truy vấn riêng, không bao gồm HTTPS qua Internet, thiết bị thật hoặc suy luận thật.
