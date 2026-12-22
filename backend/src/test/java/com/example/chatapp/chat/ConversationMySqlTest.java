package com.example.chatapp.chat;

import com.example.chatapp.chat.controller.ConversationController;
import com.example.chatapp.chat.dto.ChatMessageDto.Send;
import com.example.chatapp.chat.dto.ChatMessageDto.Type;
import com.example.chatapp.chat.dto.ConversationDto.Detail;
import com.example.chatapp.chat.dto.ConversationDto.Direct;
import com.example.chatapp.chat.dto.ConversationDto.Summary;
import com.example.chatapp.chat.repository.ConversationRepository;
import com.example.chatapp.chat.repository.DirectChatRepository;
import com.example.chatapp.chat.repository.MessageViewRepository;
import com.example.chatapp.chat.service.ConversationService;
import com.example.chatapp.chat.service.DirectChatService;
import com.example.chatapp.chat.service.MessageSendService;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.realtime.RealtimePublisher;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@EnabledIfEnvironmentVariable(named = "CHAT_SEND_TEST_DB_URL", matches = ".+")
@SpringJUnitConfig(ConversationMySqlTest.Config.class)
class ConversationMySqlTest {
    @TestConfiguration(proxyBeanMethods = false)
    @Import({MessageSendMySqlTest.Config.class, ConversationController.class, ConversationService.class,
            DirectChatService.class, DirectChatRepository.class, ConversationRepository.class, MessageViewRepository.class})
    // The cursor codec and the after-commit listener are package-private service components.
    @ComponentScan(basePackageClasses = ConversationService.class, useDefaultFilters = false,
            includeFilters = @ComponentScan.Filter(type = FilterType.REGEX, pattern = ".*[.](ChatCursor|ConversationEvents)"))
    static class Config {
        @Bean RealtimePublisher realtime() { return mock(RealtimePublisher.class); }
    }

    @Autowired ConversationController controller;
    @Autowired ConversationService service;
    @Autowired DirectChatService legacy;
    @Autowired MessageSendService messages;
    @Autowired JpaTransactionManager transactions;
    @Autowired JdbcClient jdbc;
    @Autowired RealtimePublisher realtime;
    long a, b;

    @BeforeEach
    void setup() {
        clearInvocations(realtime);
        a = user("Alice");
        b = user("Bình");
    }

    @Test
    void openOncePerPairWithPersonalizedUpdates() {
        var first = controller.open(new CurrentUser(a, UUID.randomUUID()), new Direct(b));
        var second = controller.open(new CurrentUser(b, UUID.randomUUID()), new Direct(a));
        assertEquals(201, first.getStatusCode().value());
        assertEquals(200, second.getStatusCode().value());
        assertEquals(first.getBody().conversationId(), second.getBody().conversationId());
        assertEquals("Bình", first.getBody().name());
        assertEquals("Alice", second.getBody().name());
        assertNull(first.getBody().lastMessage());
        verifyUpdate(a, first.getBody());
        verifyUpdate(b, second.getBody());
        verifyNoMoreInteractions(realtime);
    }

    private void verifyUpdate(long recipient, Detail detail) {
        var expected = new Summary(detail.conversationId(), detail.type(), detail.name(), detail.avatarFileId(),
                detail.lastMessage(), detail.unreadCount(), detail.updatedAt());
        verify(realtime).publishToUsers(eq(List.of(recipient)), argThat(event ->
                "conversation.updated".equals(event.type()) && expected.equals(event.data())));
    }

    @Test
    void rollbackDoesNotPublishOrPersist() {
        new TransactionTemplate(transactions).executeWithoutResult(tx -> {
            service.open(a, b);
            verifyNoInteractions(realtime);
            tx.setRollbackOnly();
        });
        verifyNoInteractions(realtime);
        assertTrue(service.list(a, null, null, 20).items().isEmpty());
    }

    @Test
    void concurrentReverseOpenAndLegacyReuseOnePair() throws Exception {
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> { start.await(5, TimeUnit.SECONDS); return service.open(a, b); });
            var two = pool.submit(() -> { start.await(5, TimeUnit.SECONDS); return service.open(b, a); });
            var left = one.get(10, TimeUnit.SECONDS);
            var right = two.get(10, TimeUnit.SECONDS);
            assertNotEquals(left.created(), right.created());
            assertEquals(left.conversation().conversationId(), right.conversation().conversationId());
            assertEquals(left.conversation().conversationId(), Long.toString(legacy.open(b, a).conversationId()));
        }
        verify(realtime, times(2)).publishToUsers(anyCollection(), argThat(event -> "conversation.updated".equals(event.type())));
        assertEquals(1, service.list(a, null, null, 20).items().size());
    }

    @Test
    void filterAndTiedTimestampsRespectMembershipAndCursor() {
        String direct = service.open(a, b).conversation().conversationId();
        long group = group("Bình %_");
        long removed = group("Bình hidden");
        jdbc.sql("UPDATE conversation_members SET left_at=joined_at,left_reason='LEFT' WHERE conversation_id=?")
                .param(removed).update();
        jdbc.sql("UPDATE conversations SET updated_at='2026-01-01 10:00:00.123' WHERE id IN (?,?)")
                .params(group, Long.valueOf(direct)).update();
        var onlyGroups = service.list(a, null, null, 1, ConversationService.Kind.GROUP);
        assertEquals(Long.toString(group), onlyGroups.items().getFirst().conversationId());
        assertFalse(onlyGroups.hasMore());
        var page = service.list(a, " Bình ", null, 1);
        assertEquals(Long.toString(group), page.items().getFirst().conversationId());
        assertTrue(page.hasMore());
        var end = service.list(a, "Bình", page.nextCursor(), 1);
        assertEquals(direct, end.items().getFirst().conversationId());
        assertFalse(end.hasMore());
        assertNull(end.nextCursor());
        assertEquals(1, service.list(a, "%_", null, 20).items().size());
        assertEquals(1, service.list(b, null, null, 20).items().size());
        assertThrows(ApiException.class, () -> service.list(a, "other", page.nextCursor(), 1));
        assertThrows(ApiException.class, () -> service.list(b, "Bình", page.nextCursor(), 1));
    }

    @Test
    void completedVideoMovesChatAheadOfTextWithoutChangingReadStateOrCursor() {
        long id = Long.parseLong(service.open(a, b).conversation().conversationId());
        var message = messages.send(b, id, new Send(UUID.randomUUID(), Type.TEXT, "Hi", null, List.of())).message();
        long other = group("Other");
        long room = insert("""
                INSERT INTO call_rooms(conversation_id,caller_id,client_id,media,status,ended_at)
                VALUES (?,?,?,'VIDEO','CANCELLED',CURRENT_TIMESTAMP(3)+INTERVAL 1 MINUTE)
                """, id, b, UUID.randomUUID().toString());
        jdbc.sql("INSERT INTO call_room_members(room_id,user_id,state) VALUES (?,?,'LEFT'),(?,?,'INVITED')")
                .params(room, b, room, a).update();
        var page = service.list(a, null, null, 1);
        var row = page.items().getFirst();
        assertEquals(Long.toString(id), row.conversationId());
        assertEquals(message.messageId(), row.lastMessage().messageId());
        assertEquals(1, row.unreadCount());
        assertEquals("VIDEO", row.lastCall().media());
        assertEquals("CANCELLED", row.lastCall().status());
        assertEquals(Long.toString(b), row.lastCall().callerId());
        assertEquals(row.updatedAt(), row.lastCall().endedAt());
        assertEquals(row.lastCall(), service.detail(b, id).lastCall());
        assertEquals(Long.toString(other), service.list(a, null, page.nextCursor(), 1).items().getFirst().conversationId());
        jdbc.sql("UPDATE call_rooms SET ended_at=CURRENT_TIMESTAMP(3)-INTERVAL 1 MINUTE WHERE id=?").param(room).update();
        assertNull(service.detail(a, id).lastCall());
    }

    @Test
    void callOnlyPreviewIncludesDirectAudioAndExcludesRoomsOutsideMembership() {
        long id = Long.parseLong(service.open(a, b).conversation().conversationId());
        jdbc.sql("""
                INSERT INTO calls(caller_id,callee_id,client_call_id,status,ring_expires_at,ended_at)
                VALUES (?,?,?,'MISSED',UTC_TIMESTAMP(3),UTC_TIMESTAMP(3))
                """).params(b, a, UUID.randomUUID().toString()).update();
        var detail = service.detail(a, id);
        assertNull(detail.lastMessage());
        assertEquals("AUDIO", detail.lastCall().media());
        assertEquals("MISSED", detail.lastCall().status());
        long group = group("Private");
        jdbc.sql("""
                INSERT INTO call_rooms(conversation_id,caller_id,client_id,media,status,ended_at)
                VALUES (?,?,?,'VIDEO','ENDED',UTC_TIMESTAMP(3))
                """).params(group, b, UUID.randomUUID().toString()).update();
        assertNull(service.detail(a, group).lastCall());
    }

    @Test
    void limitIsCappedAndInvalidRequestsFail() {
        for (int i = 0; i < 51; i++) group("Group " + i);
        var page = service.list(a, null, null, 500);
        assertEquals(50, page.items().size());
        assertEquals(1, service.list(a, null, page.nextCursor(), 20).items().size());
        assertThrows(ApiException.class, () -> service.list(a, null, "bad", 20));
        assertThrows(ApiException.class, () -> service.list(a, null, null, 0));
        assertThrows(ApiException.class, () -> service.open(a, a));
        assertThrows(ApiException.class, () -> service.open(a, null));
        assertEquals("UNAUTHORIZED", assertThrows(ApiException.class,
                () -> controller.list(null, null, null, null, 20)).getCode());
        jdbc.sql("UPDATE users SET status='DISABLED' WHERE id=?").param(b).update();
        assertEquals("NOT_FOUND", assertThrows(ApiException.class, () -> service.open(a, b)).getCode());
    }

    @Test
    void lastMessageIncludesOrderedFilesReplyReactionsAndPerUserUnread() {
        long id = Long.parseLong(service.open(a, b).conversation().conversationId());
        var original = messages.send(a, id, new Send(UUID.randomUUID(), Type.TEXT, "Hi", null, List.of()));
        long reply = Long.parseLong(original.message().messageId());
        var files = List.of(file(), file());
        var last = messages.send(a, id, new Send(UUID.randomUUID(), Type.FILE, null, reply, files)).message();
        jdbc.sql("""
                INSERT INTO message_reactions(message_id,user_id,conversation_id,emoji)
                VALUES (?,?,?,'👍'),(?,?,?,'👍')
                """).params(last.messageId(), a, id, last.messageId(), b, id).update();
        var row = service.list(b, null, null, 1).items().getFirst();
        assertEquals(2, row.unreadCount());
        assertEquals(0, service.list(a, null, null, 1).items().getFirst().unreadCount());
        assertEquals(last.attachments(), row.lastMessage().attachments());
        assertEquals(last.replyTo(), row.lastMessage().replyTo());
        assertEquals(2L, row.lastMessage().reactionSummary().get("👍"));
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "CHAT_DIRECTORY_BENCHMARK", matches = "true")
    void compareDirectoryAndMemberPayloads() throws Exception {
        var json = new tools.jackson.databind.ObjectMapper();
        long group = group("Team");
        jdbc.sql("""
                INSERT INTO users(display_name,phone_number,email,password_hash,status)
                WITH RECURSIVE seq(n) AS (SELECT 1 UNION ALL SELECT n+1 FROM seq WHERE n<999)
                SELECT CONCAT('Peer ',n),CONCAT('+9',LPAD(?*1000+n,13,'0')),CONCAT(UUID(),'@example.test'),
                       'fixture','ACTIVE' FROM seq
                """).param(a).update();
        for (int total : List.of(10, 100, 1000)) {
            int previous = total / 10 - 1;
            int count = total - 1 - previous;
            jdbc.sql("""
                    INSERT INTO conversations(type,created_by)
                    SELECT 'DIRECT',? FROM users WHERE id>? ORDER BY id LIMIT ?
                    """).params(a, b, count).update();
            jdbc.sql("""
                    INSERT INTO conversation_members(conversation_id,user_id)
                    SELECT id,? FROM conversations WHERE created_by=? AND type='DIRECT' AND NOT EXISTS
                        (SELECT 1 FROM direct_conversations WHERE conversation_id=conversations.id)
                    """).params(a,a).update();
            jdbc.sql("""
                    INSERT INTO conversation_members(conversation_id,user_id)
                    SELECT c.id,u.id FROM
                    (SELECT id,ROW_NUMBER() OVER(ORDER BY id) n FROM conversations WHERE created_by=? AND type='DIRECT') c
                    JOIN (SELECT id,ROW_NUMBER() OVER(ORDER BY id) n FROM users WHERE id>?) u ON c.n=u.n
                    WHERE c.n>?
                    """).params(a,b,previous).update();
            jdbc.sql("""
                    INSERT INTO direct_conversations(conversation_id,user_low,user_high)
                    SELECT c.id,?,m.user_id FROM conversations c JOIN conversation_members m ON m.conversation_id=c.id
                    WHERE c.created_by=? AND c.type='DIRECT' AND m.user_id<>?
                    AND NOT EXISTS (SELECT 1 FROM direct_conversations WHERE conversation_id=c.id)
                    """).params(a,a,a).update();
            for (boolean filtered : new boolean[]{false,true}) {
                String cursor = null;
                int requests = 0, bytes = 0, rows = 0;
                long start = System.nanoTime();
                do {
                    var page = service.list(a, null, cursor, 50, filtered ? ConversationService.Kind.GROUP : null);
                    requests++;
                    bytes += json.writeValueAsBytes(page).length;
                    rows += page.items().size();
                    cursor = page.nextCursor();
                } while (cursor != null);
                assertEquals(filtered ? 1 : total, rows);
                System.out.printf("DIRECTORY n=%d filtered=%s calls=%d bytes=%d elapsedMs=%d%n",
                        total, filtered, requests, bytes, (System.nanoTime()-start)/1_000_000);
            }
        }
        jdbc.sql("""
                INSERT INTO conversation_members(conversation_id,user_id)
                SELECT ?,id FROM users WHERE id>? ORDER BY id LIMIT 255
                """).params(group,b).update();
        String after = null;
        int details = 0, history = 0;
        for (int i=0; i<10; i++) {
            jdbc.sql("""
                    INSERT INTO messages(conversation_id,sender_id,client_message_id,original_text)
                    VALUES (?,?,UUID(),'hello')
                    """).params(group,a).update();
            jdbc.sql("""
                    UPDATE conversations SET last_message_id=(SELECT MAX(id) FROM messages WHERE conversation_id=?)
                    WHERE id=?
                    """).params(group,group).update();
            var detail = service.detail(a,group);
            assertEquals(256, detail.members().size());
            details += json.writeValueAsBytes(detail).length;
            var page = service.history(a,group,null,after,30);
            assertEquals(1, page.items().size());
            history += json.writeValueAsBytes(page).length;
            after = page.syncCursor();
            Thread.sleep(1000);
        }
        System.out.printf("SYNC members=256 messages=10 historyBytes=%d detailBytes=%d%n", history, details);
    }

    private long group(String title) {
        long id = insert("INSERT INTO conversations(type,title,created_by) VALUES ('GROUP',?,?)", title, a);
        jdbc.sql("INSERT INTO conversation_members(conversation_id,user_id) VALUES (?,?)").params(id, a).update();
        return id;
    }

    private String file() {
        return Long.toString(insert("""
                INSERT INTO files(owner_id,kind,original_name,mime_type,size_bytes,storage_key)
                VALUES (?,'FILE','test.pdf','application/pdf',100,?)
                """, a, UUID.randomUUID().toString()));
    }

    private long user(String name) {
        UUID uuid = UUID.randomUUID();
        return insert("""
                INSERT INTO users(phone_number,email,password_hash,display_name,status)
                VALUES (?,?,'fixture',?,'ACTIVE')
                """, "+84" + String.format("%09d", Math.floorMod(uuid.getLeastSignificantBits(), 1000000000L)),
                uuid + "@example.invalid", name);
    }

    private long insert(String sql, Object... args) {
        var key = new GeneratedKeyHolder();
        jdbc.sql(sql).params(args).update(key);
        return key.getKey().longValue();
    }
}
