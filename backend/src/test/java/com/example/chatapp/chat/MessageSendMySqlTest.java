package com.example.chatapp.chat;

import com.example.chatapp.chat.dto.ChatMessageDto.Result;
import com.example.chatapp.chat.dto.ChatMessageDto.Send;
import com.example.chatapp.chat.dto.ChatMessageDto.Type;
import com.example.chatapp.chat.repository.MessageSendRepository;
import com.example.chatapp.chat.service.MessageFileBinder;
import com.example.chatapp.chat.service.MessageSendService;
import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.common.exception.ApiException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

// Use only a disposable schema initialized from database/schema.sql.
@EnabledIfEnvironmentVariable(named = "CHAT_SEND_TEST_DB_URL", matches = ".+")
class MessageSendMySqlTest {
    private JdbcClient jdbc;
    private TransactionTemplate tx;
    private MessageSendService service;
    private final AtomicInteger deliveries = new AtomicInteger();
    private long sender, peer, conversation, file;
    private boolean failAfterAttach;

    @BeforeEach
    void setup() {
        var data = new DriverManagerDataSource(System.getenv("CHAT_SEND_TEST_DB_URL"),
                System.getenv("CHAT_SEND_TEST_DB_USER"), System.getenv("CHAT_SEND_TEST_DB_PASSWORD"));
        jdbc = JdbcClient.create(data);
        tx = new TransactionTemplate(new DataSourceTransactionManager(data));
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        sender = user();
        peer = user();
        conversation = insert("INSERT INTO conversations(type,created_by) VALUES ('DIRECT',?)", sender);
        jdbc.sql("INSERT INTO conversation_members(conversation_id,user_id) VALUES (?,?),(?,?)")
                .params(conversation, sender, conversation, peer).update();
        jdbc.sql("INSERT INTO direct_conversations(conversation_id,user_low,user_high) VALUES (?,?,?)")
                .params(conversation, sender, peer).update();
        file = insert("""
                INSERT INTO files(owner_id,kind,original_name,mime_type,size_bytes,duration_ms,storage_key)
                VALUES (?,'VOICE','voice.m4a','audio/mp4',2048,500,?)
                """, sender, UUID.randomUUID().toString());

        // Test double for Media. No production storage or Media service is invoked.
        var repository = new MessageSendRepository(jdbc);
        record Lock(long owner, AttachmentDto.Kind kind, List<AttachmentDto> attachments)
                implements MessageFileBinder.LockedFiles {}
        MessageFileBinder binding = new MessageFileBinder() {
            @Override
            public LockedFiles lockForMessage(long owner, AttachmentDto.Kind kind, List<Long> ids) {
                var files = ids.stream().map(id -> jdbc.sql("""
                        SELECT kind,status,original_name,mime_type,size_bytes,duration_ms
                        FROM files WHERE id=? AND owner_id=? FOR UPDATE
                        """).params(id, owner).query((rs, n) -> {
                    if (!kind.name().equals(rs.getString("kind"))) {
                        throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Wrong kind");
                    }
                    if (!"PENDING".equals(rs.getString("status"))) {
                        throw new ApiException(HttpStatus.CONFLICT, "CONFLICT", "File unavailable");
                    }
                    return new AttachmentDto(id.toString(), kind, rs.getString("original_name"),
                            rs.getString("mime_type"), rs.getLong("size_bytes"),
                            rs.getObject("duration_ms", Long.class), null, null, false);
                }).optional().orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Missing file")))
                        .toList();
                return new Lock(owner, kind, files);
            }

            @Override
            public void markAttached(LockedFiles lockedFiles) {
                Lock lock = (Lock) lockedFiles;
                for (var item : lock.attachments()) {
                    assertEquals(1, jdbc.sql("SELECT COUNT(*) FROM message_attachments WHERE file_id=?")
                            .param(Long.valueOf(item.fileId())).query(Integer.class).single());
                    int changed = jdbc.sql("""
                            UPDATE files SET status='ATTACHED',attached_at=UTC_TIMESTAMP(3)
                            WHERE id=? AND owner_id=? AND kind=? AND status='PENDING'
                            """).params(Long.valueOf(item.fileId()), lock.owner(), lock.kind().name()).update();
                    if (changed != 1) throw new ApiException(HttpStatus.CONFLICT, "CONFLICT", "File unavailable");
                }
                if (failAfterAttach) throw new IllegalStateException("Simulated failure");
            }
        };
        service = new MessageSendService(repository, Optional.of(binding), event -> {
            if (event instanceof MessageSendService.Delivery) deliveries.incrementAndGet();
        });
    }

    @Test
    void groupTextAndReplyRespectMembership() {
        long group = insert("INSERT INTO conversations(type,title,created_by) VALUES ('GROUP','fixture',?)", sender);
        long former = user();
        jdbc.sql("INSERT INTO conversation_members(conversation_id,user_id) VALUES (?,?),(?,?),(?,?)")
                .params(group, sender, group, peer, group, former).update();
        jdbc.sql("""
                UPDATE conversation_members SET left_at=CURRENT_TIMESTAMP(3),left_reason='LEFT'
                WHERE conversation_id=? AND user_id=?
                """).params(group, former).update();
        var text = new Send(UUID.randomUUID(), Type.TEXT, "Hi", null, List.of());
        var result = tx.execute(s -> service.send(sender, group, text));
        long messageId = Long.parseLong(result.message().messageId());
        var reply = new Send(UUID.randomUUID(), Type.TEXT, "Hello", messageId, List.of());
        assertEquals("Hi", tx.execute(s -> service.send(peer, group, reply)).message().replyTo().preview());
        assertEquals("NOT_FOUND", assertThrows(ApiException.class,
                () -> tx.execute(s -> service.send(former, group, text))).getCode());
        assertEquals(0, jdbc.sql("SELECT unread_count FROM conversation_members WHERE user_id=?")
                .param(former).query(Integer.class).single());
        assertEquals(2, deliveries.get());
    }

    @Test
    void wrongOwnerMissingFileAndWrongKindLeaveNoLinks() {
        var voice = new Send(UUID.randomUUID(), Type.VOICE, null, null, List.of(Long.toString(file)));
        var image = new Send(UUID.randomUUID(), Type.IMAGE, null, null, List.of(Long.toString(file)));
        var missing = new Send(UUID.randomUUID(), Type.VOICE, null, null, List.of(Long.toString(Long.MAX_VALUE)));
        assertEquals("NOT_FOUND", assertThrows(ApiException.class,
                () -> tx.execute(s -> service.send(peer, conversation, voice))).getCode());
        assertEquals("NOT_FOUND", assertThrows(ApiException.class,
                () -> tx.execute(s -> service.send(sender, conversation, missing))).getCode());
        assertEquals("VALIDATION_ERROR", assertThrows(ApiException.class,
                () -> tx.execute(s -> service.send(sender, conversation, image))).getCode());
        assertEquals(0, count("messages"));
        assertEquals(0, count("message_attachments"));
        assertEquals(0, deliveries.get());
    }

    @Test
    void rollbackRestoresPendingFile() {
        failAfterAttach = true;
        assertThrows(IllegalStateException.class, () -> send(UUID.randomUUID()));
        assertEquals("PENDING", jdbc.sql("SELECT status FROM files WHERE id=?").param(file).query(String.class).single());
        assertEquals(0, count("messages"));
        assertEquals(0, count("message_attachments"));
        assertEquals(0, deliveries.get());
    }

    @Test
    void retryAndCompetingSend() {
        UUID first = UUID.randomUUID();
        Result created = send(first);
        assertTrue(created.created());
        Result replay = send(first);
        assertFalse(replay.created());
        assertEquals(created.message().messageId(), replay.message().messageId());
        assertEquals(Long.toString(file), replay.message().attachments().getFirst().fileId());
        assertEquals("CONFLICT", assertThrows(ApiException.class, () -> send(UUID.randomUUID())).getCode());
        checkSingleSend();
    }

    @Test
    void concurrentDifferentRequestsCannotShareOnePendingFile() throws Exception {
        race(UUID.randomUUID(), UUID.randomUUID(), 409);
    }

    @Test
    void concurrentSameRequestCreatesOnlyOnce() throws Exception {
        UUID id = UUID.randomUUID();
        race(id, id, 200);
    }

    private void race(UUID a, UUID b, int otherStatus) throws Exception {
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> attempt(start, a));
            var two = pool.submit(() -> attempt(start, b));
            var statuses = List.of(one.get(15, TimeUnit.SECONDS), two.get(15, TimeUnit.SECONDS));
            assertTrue(statuses.contains(201) && statuses.contains(otherStatus), statuses.toString());
        }
        checkSingleSend();
    }

    private int attempt(CyclicBarrier start, UUID id) throws Exception {
        start.await(5, TimeUnit.SECONDS);
        try {
            return send(id).created() ? 201 : 200;
        } catch (ApiException failure) {
            return failure.getStatus().value();
        }
    }

    private void checkSingleSend() {
        assertEquals(1, count("messages"));
        assertEquals(1, count("message_attachments"));
        assertEquals(1, deliveries.get());
        assertEquals(1, jdbc.sql("SELECT unread_count FROM conversation_members WHERE conversation_id=? AND user_id=?")
                .params(conversation, peer).query(Integer.class).single());
    }

    private int count(String table) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table + " WHERE conversation_id=?")
                .param(conversation).query(Integer.class).single();
    }

    private Result send(UUID id) {
        return tx.execute(status -> service.send(sender, conversation,
                new Send(id, Type.VOICE, null, null, List.of(Long.toString(file)))));
    }

    private long user() {
        var uuid = UUID.randomUUID();
        return insert("""
                INSERT INTO users(phone_number,email,password_hash,display_name,status)
                VALUES (?,?, 'fixture','test','ACTIVE')
                """, "+84" + String.format("%09d", Math.floorMod(uuid.getLeastSignificantBits(), 1000000000L)),
                uuid + "@example.invalid");
    }

    private long insert(String sql, Object... args) {
        var key = new GeneratedKeyHolder();
        jdbc.sql(sql).params(args).update(key);
        return key.getKey().longValue();
    }
}
