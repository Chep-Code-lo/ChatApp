package com.example.chatapp.ai.repository;

import com.example.chatapp.chat.repository.ConversationRepository;
import com.example.chatapp.chat.repository.MessageViewRepository;
import com.example.chatapp.chat.service.ChatCursor;
import com.example.chatapp.chat.service.ConversationService;
import com.example.chatapp.common.exception.ApiException;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import static org.junit.jupiter.api.Assertions.*;

/** Only for a local, disposable schema. Test rows use fresh identities and are never deleted. */
@EnabledIfEnvironmentVariable(named = "AI_TEST_DB_URL", matches = "jdbc:mysql://(127[.]0[.]0[.]1|localhost):[0-9]+/.+")
@SpringJUnitConfig(AiContextMySqlTest.Config.class)
class AiContextMySqlTest {
    @Configuration(proxyBeanMethods = false)
    @Import({ChatCursor.class, AiContextRepository.class})
    static class Config {
        @Bean(destroyMethod = "close")
        HikariDataSource pool() {
            var config = new HikariConfig();
            config.setJdbcUrl(System.getenv("AI_TEST_DB_URL"));
            config.setUsername(System.getenv("AI_TEST_DB_USER"));
            config.setPassword(System.getenv("AI_TEST_DB_PASSWORD"));
            // Match the application pool even when MySQL inherits a non-UTC system zone.
            config.setConnectionInitSql("SET time_zone = '+00:00'");
            config.setMaximumPoolSize(8);
            return new HikariDataSource(config);
        }
        @Bean JdbcClient jdbc(HikariDataSource pool) { return JdbcClient.create(pool); }
    }

    @Autowired AiContextRepository repo;
    @Autowired ChatCursor cursors;
    @Autowired JdbcClient jdbc;
    @Autowired HikariDataSource pool;
    long viewer, author, chat, other;
    long revision;

    @BeforeEach
    void prepare() {
        viewer = user("An");
        author = user("Bình");
        chat = group();
        other = group();
        assertFalse(repo.preferences(viewer).enabled());
        revision = repo.save(viewer, true, true, "vi", repo.preferences(viewer).revision()).revision();
        repo.save(author, true, true, "en", repo.preferences(author).revision());
    }

    @Test
    void staleDeviceCannotRestoreSharingAndAuthorCanShareWithoutUsingAi() {
        var initial = repo.preferences(author);
        assertEquals("AI_SETTINGS_CHANGED", error(() -> repo.save(author, true, true, "vi", 0)));
        var disabled = repo.save(author, true, false, "vi", initial.revision());
        assertEquals("AI_SETTINGS_CHANGED", error(() -> repo.save(author, true, true, "en", initial.revision())));
        assertFalse(repo.preferences(author).shareContent());
        repo.save(author, false, true, "vi", disabled.revision());
        long id = message(chat, author, "Shared");
        assertEquals(id, repo.message(viewer, id, true).id());
        assertFalse(repo.preferences(author).enabled());
    }

    @Test
    void activeMembershipConsentAndSourceRevisionAreRequiredEvenAfterRetrieval() {
        long outsider = user("Cường");
        long id = message(chat, author, "Họp lúc 8 giờ");
        var original = repo.recent(viewer, chat, id, 8).lines();
        assertEquals(1, original.size());
        assertEquals("AI_ACCESS_DENIED", error(() -> repo.recent(outsider, chat, null, 8)));
        assertEquals("AI_ACCESS_DENIED", error(() -> repo.recent(viewer, other, id, 8)));
        assertEquals("AI_ACCESS_DENIED", error(() -> repo.message(outsider, id, false)));
        repo.recheck(viewer, chat, original, revision);
        repo.save(author, false, false, "vi", repo.preferences(author).revision());
        assertEquals("AI_CONSENT_REQUIRED", error(() -> repo.message(viewer, id, true)));
        assertEquals(id, repo.message(viewer, id, false).id());
        assertTrue(repo.recent(viewer, chat, null, 8).lines().isEmpty());
        repo.save(author, true, true, "vi", repo.preferences(author).revision());
        assertEquals("AI_SOURCE_CHANGED", error(() -> repo.recheck(viewer, chat, original, revision)));
        var restored = repo.recent(viewer, chat, id, 8).lines();
        jdbc.sql("UPDATE messages SET original_text='changed' WHERE id=?").param(id).update();
        assertEquals("AI_SOURCE_CHANGED", error(() -> repo.recheck(viewer, chat, restored, revision)));
        var updated = repo.recent(viewer, chat, id, 8).lines();
        repo.save(viewer, false, false, "vi", repo.preferences(viewer).revision());
        assertEquals("AI_CONSENT_REQUIRED", error(() -> repo.recheck(viewer, chat, updated, revision)));
        repo.save(viewer, true, true, "vi", repo.preferences(viewer).revision());
        jdbc.sql("""
                UPDATE conversation_members SET left_at=UTC_TIMESTAMP(3),left_reason='LEFT'
                WHERE conversation_id=? AND user_id=?
                """).params(chat, viewer).update();
        assertEquals("AI_ACCESS_DENIED", error(() -> repo.recheck(viewer, chat, updated, revision)));
        assertEquals("AI_ACCESS_DENIED", error(() -> repo.search(viewer, chat, "lịch họp", 5)));
    }

    @Test
    void anExcludedAnchorNeverFallsBackToAnEarlierMessageOrAsksTheViewerToOptInAgain() {
        long source = message(chat, author, "Eligible earlier text");
        for (String type : List.of("IMAGE", "VIDEO", "FILE", "VOICE")) {
            long attachment = insert("""
                    INSERT INTO messages(conversation_id,sender_id,client_message_id,type)
                    VALUES (?,?,UUID(),?)
                    """, chat, author, type);
            assertTrue(repo.recent(viewer, chat, attachment, 8).lines().isEmpty(), type);
            assertEquals("AI_ACCESS_DENIED", error(() -> repo.recent(viewer, other, attachment, 8)));
        }
        long forwarded = insert("""
                INSERT INTO messages(conversation_id,sender_id,client_message_id,original_text,forwarded_from_message_id)
                VALUES (?,?,UUID(),'copy',?)
                """, chat, author, source);
        assertTrue(repo.recent(viewer, chat, forwarded, 8).lines().isEmpty());
        long mine = message(chat, viewer, "Still eligible");
        long unshared = message(chat, author, "Private");
        repo.save(author, true, false, "vi", repo.preferences(author).revision());
        assertEquals(List.of(mine), ids(repo.recent(viewer, chat, mine, 8)));
        assertTrue(repo.recent(viewer, chat, unshared, 8).lines().isEmpty());
        repo.save(viewer, false, false, "vi", repo.preferences(viewer).revision());
        assertEquals("AI_CONSENT_REQUIRED", error(() -> repo.recent(viewer, chat, unshared, 8)));
    }

    @Test
    void noCrossChatForwardedMediaBlockedOrUnsharedContent() {
        message(other, author, "Private");
        long source = message(chat, author, "Nội dung gốc");
        jdbc.sql("""
                INSERT INTO messages(conversation_id,sender_id,client_message_id,type,original_text,forwarded_from_message_id)
                VALUES (?,?,UUID(),'IMAGE','caption',NULL),(?,?,UUID(),'TEXT','forwarded',?)
                """).params(chat, viewer, chat, viewer, source).update();
        assertEquals(List.of(source), ids(repo.recent(viewer, chat, null, 8)));
        jdbc.sql("INSERT INTO user_blocks(blocker_id,blocked_id) VALUES (?,?)").params(author, viewer).update();
        assertTrue(repo.recent(viewer, chat, null, 8).lines().isEmpty());
        assertEquals("AI_CONSENT_REQUIRED", error(() -> repo.message(viewer, source, true)));
    }

    @Test
    void unreadWindowCanBeUsedAfterMarkReadWithoutIncludingLaterSends() {
        long read = message(chat, author, "old");
        long first = message(chat, author, "first");
        message(chat, viewer, "own");
        long last = message(chat, author, "last");
        jdbc.sql("UPDATE conversations SET last_message_id=? WHERE id=?").params(last,chat).update();
        jdbc.sql("UPDATE conversation_members SET last_read_message_id=?,unread_count=2 WHERE user_id=? AND conversation_id=?")
                .params(read,viewer,chat).update();
        var rows = new ConversationRepository(jdbc);
        var conversations = new ConversationService(rows, new MessageViewRepository(jdbc), null, null, cursors, null);
        var detail = conversations.detail(viewer, chat);
        assertEquals(2, detail.unreadCount());
        assertNotNull(detail.unreadToken());
        assertTrue(rows.advanceRead(viewer, chat, last));
        message(chat, author, "later");
        var window = repo.summary(viewer, chat, "UNREAD", null, null, detail.unreadToken(), 50);
        assertEquals(List.of(first, last), ids(window));
        assertEquals(0, conversations.detail(viewer,chat).unreadCount());
        assertThrows(ApiException.class, () -> repo.summary(author,chat,"UNREAD",null,null,detail.unreadToken(),50));
        assertThrows(ApiException.class, () -> repo.summary(viewer,other,"UNREAD",null,null,detail.unreadToken(),50));
        assertTrue(repo.summary(viewer,chat,"LAST_N",null,null,null,2).truncated());
    }

    @Test
    void blockedDirectConversationsAndClosedGroupsCannotBeProcessed() {
        long direct = insert("INSERT INTO conversations(type,created_by) VALUES ('DIRECT',?)", viewer);
        jdbc.sql("INSERT INTO conversation_members(conversation_id,user_id) VALUES (?,?),(?,?)")
                .params(direct,viewer,direct,author).update();
        jdbc.sql("INSERT INTO direct_conversations(conversation_id,user_low,user_high) VALUES (?,?,?)")
                .params(direct,viewer,author).update();
        message(direct, author, "hello");
        var rows = repo.recent(viewer, direct, null, 5).lines();
        assertEquals(1, rows.size());
        jdbc.sql("INSERT INTO user_blocks(blocker_id,blocked_id) VALUES (?,?)").params(viewer, author).update();
        assertEquals("AI_ACCESS_DENIED", error(() -> repo.recheck(viewer, direct, rows, revision)));
        assertEquals("AI_ACCESS_DENIED", error(() -> repo.recent(author, direct, null, 5)));
        jdbc.sql("UPDATE conversations SET status='CLOSED' WHERE id=?").param(chat).update();
        assertEquals("AI_ACCESS_DENIED", error(() -> repo.recent(viewer, chat, null, 5)));
    }

    @Test
    void dateAndRelatedFiltersDoNotIncludeUnrelatedMessages() {
        long id = message(chat, author, "Yesterday");
        jdbc.sql("UPDATE messages SET created_at='2025-01-01 03:00:00' WHERE id=?").param(id).update();
        long question = message(chat, viewer, "Dự án tới đâu?");
        long reply = message(chat, author, "Xong rồi");
        jdbc.sql("UPDATE messages SET reply_to_id=? WHERE id=?").params(question,reply).update();
        long mention = message(chat, author, "@An vui lòng kiểm tra");
        message(chat, author, "Unrelated");
        var start = java.time.Instant.parse("2025-01-01T00:00:00Z");
        assertEquals(List.of(id), ids(repo.summary(viewer,chat,"DATE_RANGE",start,start.plusSeconds(86400),null,50)));
        assertEquals(List.of(question,reply,mention), ids(repo.summary(viewer,chat,"RELATED_TO_ME",null,null,null,50)));
    }

    @Test
    void bilingualRetrieval() {
        long deadline = message(chat, author, "Deadline nộp đồ án 25/12.");
        long login = message(chat, author, "Đã sửa lỗi đăng nhập trên thiết bị mới.");
        long backend = message(chat, author, "Bình phụ trách backend.");
        long sql = message(chat, author, "Hôm qua đã chốt MySQL 8.4.");
        long second = message(chat, viewer, "Chốt Java 21.");
        long link = message(chat, author, "Link tài liệu https://example.test/report");
        long yesterday = message(chat, author, "Họp phân công");
        jdbc.sql("UPDATE messages SET created_at=UTC_TIMESTAMP(3)-INTERVAL 1 DAY WHERE id=?")
                .param(yesterday).update();
        message(other, author, "Deadline nộp đồ án 24/12.");
        List<Example> examples = List.of(
                new Example("Deadline đồ án ngày nào?", List.of(deadline)),
                new Example("What was the deadline?", List.of(deadline)),
                new Example("Hạn nộp đồ án?", List.of(deadline)),
                new Example("Tìm lại tin nhắn nói về lỗi đăng nhập", List.of(login)),
                new Example("Ai phụ trách backend?", List.of(backend)),
                new Example("Who is responsible for backend?", List.of(backend)),
                new Example("Hôm qua có gì?", List.of(yesterday)),
                new Example("What was decided?", List.of(sql, second)),
                new Example("Ai đã gửi đường dẫn tài liệu?", List.of(link)),
                new Example("Giá vé Sao Hỏa?", List.of()),
                new Example("What is the weather in London?", List.of()));
        for (var example : examples) {
            var actual = ids(repo.search(viewer, chat, example.question, 5));
            assertTrue(example.expected.isEmpty() ? actual.isEmpty() : actual.containsAll(example.expected),
                    () -> example + ", got " + actual);
            assertTrue(actual.stream().allMatch(id -> id >= deadline && id <= yesterday));
        }
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "AI_TEST_BENCHMARK", matches = "true")
    void benchmark() throws Exception {
        var bench = new ContextBenchmark(pool, cursors);
        for (int n : new int[]{10, 100, 1_000, 10_000, 100_000}) {
            bench.run(viewer, author, group(), n);
        }
    }

    record Example(String question, List<Long> expected) {}

    static List<Long> ids(AiContextRepository.Window window) {
        return window.lines().stream().map(AiContextRepository.Line::id).toList();
    }

    static String error(Runnable operation) {
        return assertThrows(ApiException.class, operation::run).getCode();
    }

    private long user(String name) {
        long phone = ThreadLocalRandom.current().nextLong(100000000000L, 999999999999L);
        return insert("""
                INSERT INTO users(phone_number,email,password_hash,display_name,status)
                VALUES (?,?,'fixture',?,'ACTIVE')
                """, "+" + phone, UUID.randomUUID() + "@example.test", name);
    }

    long group() {
        long id = insert("INSERT INTO conversations(type,title,created_by) VALUES ('GROUP','AI fixture',?)",viewer);
        jdbc.sql("INSERT INTO conversation_members(conversation_id,user_id) VALUES (?,?),(?,?)")
                .params(id,viewer,id,author).update();
        return id;
    }

    private long message(long conversation, long sender, String text) {
        return insert("INSERT INTO messages(conversation_id,sender_id,client_message_id,original_text) VALUES (?,?,UUID(),?)",
                conversation,sender,text);
    }

    private long insert(String sql, Object... values) {
        var keys = new GeneratedKeyHolder();
        jdbc.sql(sql).params(values).update(keys, "id");
        return keys.getKey().longValue();
    }
}
