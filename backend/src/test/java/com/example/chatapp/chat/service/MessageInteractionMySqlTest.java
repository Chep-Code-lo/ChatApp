package com.example.chatapp.chat.service;

import com.example.chatapp.chat.dto.MessageInteractionDto.ForwardRequest;
import com.example.chatapp.chat.dto.MessageInteractionDto.ForwardResult;
import com.example.chatapp.chat.dto.MessageInteractionDto.ReactionRequest;
import com.example.chatapp.chat.dto.MessageInteractionDto.ReactionUpdated;
import com.example.chatapp.chat.repository.MessageInteractionRepository;
import com.example.chatapp.chat.repository.MessageSendRepository;
import com.example.chatapp.chat.repository.MessageViewRepository;
import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.ratelimit.MessageRateLimit;
import com.example.chatapp.realtime.RealtimePublisher;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** Run only on a disposable MySQL database initialized from database/schema.sql. */
@EnabledIfEnvironmentVariable(named = "CHAT_SEND_TEST_DB_URL", matches = ".+")
@SpringJUnitConfig(MessageInteractionMySqlTest.Config.class)
class MessageInteractionMySqlTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @Import({MessageInteractionService.class, MessageInteractionRepository.class, MessageSendRepository.class,
            MessageViewRepository.class, ChatCursor.class, MessageRateLimit.class})
    static class Config {
        @Bean DataSource source() {
            return new DriverManagerDataSource(System.getenv("CHAT_SEND_TEST_DB_URL"),
                    System.getenv("CHAT_SEND_TEST_DB_USER"), System.getenv("CHAT_SEND_TEST_DB_PASSWORD"));
        }

        @Bean JdbcTransactionManager manager(DataSource db) { return new JdbcTransactionManager(db); }
        @Bean JdbcClient jdbc(DataSource db) { return JdbcClient.create(db); }
        @Bean RealtimePublisher realtime() { return mock(RealtimePublisher.class); }
        @Bean JsonMapper json() { return JsonMapper.builder().build(); }

        final List<MessageSendService.Delivery> deliveries = new CopyOnWriteArrayList<>();

        @EventListener
        public void sent(MessageSendService.Delivery event) {
            deliveries.add(event);
        }
    }

    @Autowired Config config;
    @Autowired JdbcClient sql;
    @Autowired JdbcTransactionManager manager;
    @Autowired MessageInteractionService service;
    @Autowired RealtimePublisher realtime;
    @Autowired MessageRateLimit limit;
    private long sender, author, peer, origin, source, file, a, b;

    @BeforeEach
    void prepare() {
        config.deliveries.clear();
        clearInvocations(realtime);
        sender = user("Sender");
        author = user("Author");
        peer = user("Peer");
        origin = group(sender, author);
        a = group(sender, peer);
        b = group(sender, peer);
        file = insert("""
                INSERT INTO files(owner_id,kind,original_name,mime_type,size_bytes,duration_ms,storage_key,status,attached_at)
                VALUES (?,'VOICE','voice.m4a','audio/mp4',1024,1500,?,'ATTACHED',CURRENT_TIMESTAMP(3))
                """, author, UUID.randomUUID().toString());
        source = insert("""
                INSERT INTO messages(conversation_id,sender_id,client_message_id,type)
                VALUES (?,?,?,'VOICE')
                """, origin, author, UUID.randomUUID().toString());
        sql.sql("INSERT INTO message_attachments(conversation_id,message_id,file_id,kind) VALUES (?,?,?,'VOICE')")
                .params(origin, source, file).update();
    }

    @Test
    void racingForwardsReplayTheCommittedResultAndChargeEachDestinationOnce() throws Exception {
        UUID request = UUID.randomUUID();
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return service.forward(sender, source, forward(request, a, b));
            });
            var second = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return service.forward(sender, source, forward(request, b, a));
            });
            ForwardResult x = first.get(12, TimeUnit.SECONDS);
            ForwardResult y = second.get(12, TimeUnit.SECONDS);
            assertThat(x.created()).isNotEqualTo(y.created());
            assertThat(x.messages()).hasSize(2).isEqualTo(y.messages());
            for (var message : x.messages()) {
                assertThat(message.forwardedFrom().senderName()).isEqualTo("Author");
                assertThat(message.replyTo()).isNull();
                assertThat(message.attachments().getFirst().fileId()).isEqualTo(Long.toString(file));
                assertThat(message.sender().userId()).isEqualTo(Long.toString(sender));
            }
        }
        assertThat(config.deliveries).hasSize(2).allSatisfy(delivery -> {
            assertThat(delivery.event().type()).isEqualTo("message.created");
            assertThat(delivery.recipients()).containsExactlyInAnyOrder(sender, peer);
        });
        assertThat(sql.sql("SELECT COUNT(*) FROM message_attachments WHERE file_id=?")
                .param(file).query(Integer.class).single()).isEqualTo(3);
        assertThat(sql.sql("SELECT status FROM files WHERE id=?").param(file).query(String.class).single())
                .isEqualTo("ATTACHED");
        assertThat(sql.sql("SELECT unread_count FROM conversation_members WHERE conversation_id IN (?,?) AND user_id=?")
                .params(a, b, peer).query(Integer.class).list()).containsExactly(1, 1);
        expect("CONFLICT", () -> service.forward(sender, source, forward(request, a)));
        limit.acquire(sender, 58);
        assertThat(service.forward(sender, source, forward(request, a, b)).created()).isFalse();
        expect("RATE_LIMITED", () -> service.forward(sender, source, forward(UUID.randomUUID(), a)));
        assertThat(config.deliveries).hasSize(2);
        assertThat(reservations()).isOne();
    }

    @Test
    void rollbackAndInaccessibleConversationsLeaveNoPartialDeliveryOrReservation() {
        UUID key = UUID.randomUUID();
        new TransactionTemplate(manager).executeWithoutResult(status -> {
            service.forward(sender, source, forward(key, a, b));
            service.react(sender, source, new ReactionRequest("💚"));
            assertThat(config.deliveries).isEmpty();
            verifyNoInteractions(realtime);
            status.setRollbackOnly();
        });
        assertThat(service.reactions(sender, source, null, 20).items()).isEmpty();
        long foreign = group(peer, author);
        expect("NOT_FOUND", () -> service.forward(sender, source, forward(key, a, foreign)));
        expect("NOT_FOUND", () -> service.forward(peer, source, forward(key, a)));
        sql.sql("UPDATE conversations SET status='CLOSED' WHERE id=?").param(b).update();
        expect("GROUP_CLOSED", () -> service.forward(sender, source, forward(key, a, b)));
        assertThat(config.deliveries).isEmpty();
        verifyNoInteractions(realtime);
        assertThat(reservations()).isZero();
        assertThat(sql.sql("SELECT COUNT(*) FROM messages WHERE forwarded_from_message_id=?")
                .param(source).query(Integer.class).single()).isZero();
        assertThat(service.forward(sender, source, forward(key, a)).created()).isTrue();
        leave(a);
        expect("NOT_FOUND", () -> service.forward(sender, source, forward(key, a)));
    }

    @Test
    void concurrentReactionsPreserveDistinctEmojiSequencesAndTheCompleteSummary() throws Exception {
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                service.react(sender, source, new ReactionRequest("❤"));
                return null;
            });
            var second = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                service.react(author, source, new ReactionRequest("❤️"));
                return null;
            });
            first.get(12, TimeUnit.SECONDS);
            second.get(12, TimeUnit.SECONDS);
        }
        var captured = ArgumentCaptor.forClass(RealtimeEvent.class);
        verify(realtime, times(2)).publishToUsers(eq(List.of(sender, author)), captured.capture());
        assertThat(captured.getAllValues()).anySatisfy(event -> {
            var update = (ReactionUpdated) event.data();
            assertThat(update.reactionSummary()).isEqualTo(Map.of("❤", 1L, "❤️", 1L));
        });
        assertThat(service.reactions(sender, source, null, 20).items()).hasSize(2);
    }

    @Test
    void reactionChangesAreIdempotentPagedAndVisibleOnlyToMembers() {
        service.react(sender, source, new ReactionRequest("🔥"));
        service.react(sender, source, new ReactionRequest("🔥"));
        service.react(author, source, new ReactionRequest("🔥"));
        service.react(sender, source, new ReactionRequest("👍🏽"));
        var first = service.reactions(sender, source, null, 1);
        assertThat(first.hasMore()).isTrue();
        assertThat(first.items().getFirst().emoji()).isEqualTo("👍🏽");
        var next = service.reactions(sender, source, first.nextCursor(), 100);
        assertThat(next.items().getFirst().displayName()).isEqualTo("Author");
        assertThat(next.hasMore()).isFalse();
        expect("VALIDATION_ERROR", () -> service.reactions(author, source, first.nextCursor(), 1));
        expect("VALIDATION_ERROR", () -> service.reactions(sender, source, "broken", 1));
        service.removeReaction(sender, source);
        service.removeReaction(sender, source);
        var captured = ArgumentCaptor.forClass(RealtimeEvent.class);
        verify(realtime, times(4)).publishToUsers(eq(List.of(sender, author)), captured.capture());
        assertThat(captured.getAllValues()).allSatisfy(event -> assertThat(event.type())
                .isEqualTo("message.reaction.updated"));
        var updated = (ReactionUpdated) captured.getAllValues().get(2).data();
        assertThat(updated.reactionSummary()).isEqualTo(Map.of("🔥", 1L, "👍🏽", 1L));
        var removed = (ReactionUpdated) captured.getValue().data();
        assertThat(removed.emoji()).isNull();
        assertThat(removed.reactionSummary()).isEqualTo(Map.of("🔥", 1L));
        leave(origin);
        expect("NOT_FOUND", () -> service.reactions(sender, source, null, 20));
        expect("NOT_FOUND", () -> service.react(sender, source, new ReactionRequest("🔥")));
        expect("NOT_FOUND", () -> service.removeReaction(sender, source));
    }

    private void leave(long conversation) {
        sql.sql("""
                UPDATE conversation_members SET left_at=CURRENT_TIMESTAMP(3),left_reason='LEFT'
                WHERE conversation_id=? AND user_id=?
                """).params(conversation, sender).update();
    }

    private int reservations() {
        return sql.sql("SELECT COUNT(*) FROM forward_requests WHERE sender_id=?")
                .param(sender).query(Integer.class).single();
    }

    private static ForwardRequest forward(UUID key, long... ids) {
        return new ForwardRequest(key, Arrays.stream(ids).mapToObj(Long::toString).toList());
    }

    private void expect(String code, Runnable operation) {
        assertThatThrownBy(operation::run).isInstanceOfSatisfying(ApiException.class,
                error -> assertThat(error.getCode()).isEqualTo(code));
    }

    private long group(long owner, long member) {
        long id = insert("INSERT INTO conversations(type,title,created_by) VALUES ('GROUP','fixture',?)", owner);
        sql.sql("INSERT INTO conversation_members(conversation_id,user_id) VALUES (?,?),(?,?)")
                .params(id, owner, id, member).update();
        return id;
    }

    private long user(String name) {
        var uuid = UUID.randomUUID();
        return insert("""
                INSERT INTO users(phone_number,email,password_hash,display_name,status)
                VALUES (?,?, 'fixture',?,'ACTIVE')
                """, "+84" + String.format("%09d", Math.floorMod(uuid.getLeastSignificantBits(), 1000000000L)),
                uuid + "@example.invalid", name);
    }

    private long insert(String query, Object... values) {
        var key = new GeneratedKeyHolder();
        sql.sql(query).params(values).update(key);
        return key.getKey().longValue();
    }
}
