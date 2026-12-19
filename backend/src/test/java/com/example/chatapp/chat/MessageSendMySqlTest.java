package com.example.chatapp.chat;

import com.example.chatapp.common.ratelimit.MessageRateLimit;

import com.example.chatapp.chat.dto.ChatMessageDto.Result;
import com.example.chatapp.chat.dto.ChatMessageDto.Send;
import com.example.chatapp.chat.dto.ChatMessageDto.Type;
import com.example.chatapp.chat.entity.DirectConversation;
import com.example.chatapp.chat.repository.DirectConversationRepository;
import com.example.chatapp.chat.repository.MessageSendRepository;
import com.example.chatapp.chat.service.MessageSendService;
import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.media.entity.MediaFile;
import com.example.chatapp.media.repository.MediaFileRepository;
import com.example.chatapp.media.service.MediaAttachmentService;
import jakarta.persistence.EntityManagerFactory;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.context.event.EventListener;
import org.springframework.data.jpa.repository.config.EnableJpaRepositories;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.*;

// Use only a disposable schema initialized from database/schema.sql.
@EnabledIfEnvironmentVariable(named = "CHAT_SEND_TEST_DB_URL", matches = ".+")
@SpringJUnitConfig(MessageSendMySqlTest.Config.class)
class MessageSendMySqlTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableTransactionManagement
<<<<<<< HEAD
    @EnableJpaRepositories(basePackageClasses = {MediaFileRepository.class, DirectConversationRepository.class})
    @Import({MessageSendService.class, MessageSendRepository.class, MediaAttachmentService.class})
=======
    @EnableJpaRepositories(basePackageClasses = MediaFileRepository.class)
    @Import({MessageSendService.class, MessageSendRepository.class, MediaAttachmentService.class, MessageRateLimit.class})
>>>>>>> main
    static class Config {
        @Bean
        DataSource dataSource() {
            return new DriverManagerDataSource(System.getenv("CHAT_SEND_TEST_DB_URL"),
                    System.getenv("CHAT_SEND_TEST_DB_USER"), System.getenv("CHAT_SEND_TEST_DB_PASSWORD"));
        }

        @Bean
        LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource dataSource) {
            var factory = new LocalContainerEntityManagerFactoryBean();
            factory.setDataSource(dataSource);
<<<<<<< HEAD
            factory.setPackagesToScan(MediaFile.class.getPackageName(), DirectConversation.class.getPackageName());
=======
            factory.setPackagesToScan(MediaFile.class.getPackageName());
>>>>>>> main
            factory.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
            return factory;
        }

        @Bean
        JpaTransactionManager transactionManager(EntityManagerFactory factory) {
            return new JpaTransactionManager(factory);
        }

        @Bean
        JdbcClient jdbcClient(DataSource dataSource) {
            return JdbcClient.create(dataSource);
        }

        final AtomicInteger deliveries = new AtomicInteger();

        @EventListener
        void delivered(MessageSendService.Delivery delivery) {
            deliveries.incrementAndGet();
        }
    }

    @Autowired private JdbcClient jdbc;
    @Autowired private MessageSendService service;
    @Autowired private MediaAttachmentService media;
    @Autowired private JpaTransactionManager transactions;
    @Autowired private Config config;
    private long sender, peer, conversation, file;

    @BeforeEach
    void setup() {
        config.deliveries.set(0);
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
    }

    @Test
    void mediaRequiresTheChatTransaction() {
        assertThrows(IllegalTransactionStateException.class,
                () -> media.lockForMessage(sender, AttachmentDto.Kind.VOICE, List.of(file)));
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
        var result = service.send(sender, group, text);
        long messageId = Long.parseLong(result.message().messageId());
        var reply = new Send(UUID.randomUUID(), Type.TEXT, "Hello", messageId, List.of());
        assertEquals("Hi", service.send(peer, group, reply).message().replyTo().preview());
        assertEquals("NOT_FOUND", assertThrows(ApiException.class,
                () -> service.send(former, group, text)).getCode());
        assertEquals(0, jdbc.sql("SELECT unread_count FROM conversation_members WHERE user_id=?")
                .param(former).query(Integer.class).single());
        assertEquals(2, config.deliveries.get());
    }

    @Test
    void wrongOwnerMissingFileAndWrongKindLeaveNoLinks() {
        var voice = new Send(UUID.randomUUID(), Type.VOICE, null, null, List.of(Long.toString(file)));
        var image = new Send(UUID.randomUUID(), Type.IMAGE, null, null, List.of(Long.toString(file)));
        var missing = new Send(UUID.randomUUID(), Type.VOICE, null, null, List.of(Long.toString(Long.MAX_VALUE)));
        assertEquals("NOT_FOUND", assertThrows(ApiException.class,
                () -> service.send(peer, conversation, voice)).getCode());
        assertEquals("NOT_FOUND", assertThrows(ApiException.class,
                () -> service.send(sender, conversation, missing)).getCode());
        assertEquals("VALIDATION_ERROR", assertThrows(ApiException.class,
                () -> service.send(sender, conversation, image)).getCode());
        assertEquals(0, count("messages"));
        assertEquals(0, count("message_attachments"));
        assertEquals(0, config.deliveries.get());
    }

    @Test
    void rollbackRestoresPendingFile() {
        new TransactionTemplate(transactions).executeWithoutResult(status -> {
            assertTrue(send(UUID.randomUUID()).created());
            assertEquals("ATTACHED", jdbc.sql("SELECT status FROM files WHERE id=?").param(file).query(String.class).single());
            assertEquals(1, count("message_attachments"));
            assertEquals(0, config.deliveries.get());
            status.setRollbackOnly();
        });
        assertEquals("PENDING", jdbc.sql("SELECT status FROM files WHERE id=?").param(file).query(String.class).single());
        assertEquals(0, count("messages"));
        assertEquals(0, count("message_attachments"));
        assertEquals(0, config.deliveries.get());
    }

    @Test
    void multipleFilesPreserveRequestOrderOnCreateAndReplay() {
        long first = image();
        long second = image();
        var ids = List.of(Long.toString(second), Long.toString(first));
        Send request = new Send(UUID.randomUUID(), Type.IMAGE, "images", null, ids);
        var created = service.send(sender, conversation, request);
        var replay = service.send(sender, conversation, request);
        assertTrue(created.created());
        assertFalse(replay.created());
        assertEquals(ids, created.message().attachments().stream().map(AttachmentDto::fileId).toList());
        assertEquals(created.message().attachments(), replay.message().attachments());
        assertEquals(1, config.deliveries.get());
    }

    private long image() {
        return insert("""
                INSERT INTO files(owner_id,kind,original_name,mime_type,size_bytes,width,height,storage_key)
                VALUES (?,'IMAGE','sample.png','image/png',2048,20,20,?)
                """, sender, UUID.randomUUID().toString());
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
        race(conversation, UUID.randomUUID(), conversation, UUID.randomUUID(), 409);
        checkSingleSend();
    }

    @Test
    void differentConversationsCompeteForTheSamePendingFile() throws Exception {
        long group = insert("INSERT INTO conversations(type,title,created_by) VALUES ('GROUP','files',?)", sender);
        jdbc.sql("INSERT INTO conversation_members(conversation_id,user_id) VALUES (?,?),(?,?)")
                .params(group, sender, group, peer).update();
        race(conversation, UUID.randomUUID(), group, UUID.randomUUID(), 409);
        assertEquals(1, jdbc.sql("SELECT COUNT(*) FROM message_attachments WHERE file_id=?")
                .param(file).query(Integer.class).single());
        assertEquals(1, jdbc.sql("SELECT COUNT(*) FROM messages WHERE sender_id=?")
                .param(sender).query(Integer.class).single());
        assertEquals(1, jdbc.sql("SELECT SUM(unread_count) FROM conversation_members WHERE user_id=?")
                .param(peer).query(Integer.class).single());
        assertEquals(1, config.deliveries.get());
    }

    @Test
    void concurrentSameRequestCreatesOnlyOnce() throws Exception {
        UUID id = UUID.randomUUID();
        race(conversation, id, conversation, id, 200);
        checkSingleSend();
    }

    private void race(long first, UUID a, long second, UUID b, int otherStatus) throws Exception {
        var start = new CyclicBarrier(2);
        try (var pool = Executors.newFixedThreadPool(2)) {
            var one = pool.submit(() -> attempt(start, first, a));
            var two = pool.submit(() -> attempt(start, second, b));
            var statuses = List.of(one.get(15, TimeUnit.SECONDS), two.get(15, TimeUnit.SECONDS));
            assertTrue(statuses.contains(201) && statuses.contains(otherStatus), statuses.toString());
        }
    }

    private int attempt(CyclicBarrier start, long target, UUID id) throws Exception {
        start.await(5, TimeUnit.SECONDS);
        try {
            return send(target, id).created() ? 201 : 200;
        } catch (ApiException failure) {
            return failure.getStatus().value();
        }
    }

    private void checkSingleSend() {
        assertEquals(1, count("messages"));
        assertEquals(1, count("message_attachments"));
        assertEquals(1, config.deliveries.get());
        assertEquals(1, jdbc.sql("SELECT unread_count FROM conversation_members WHERE conversation_id=? AND user_id=?")
                .params(conversation, peer).query(Integer.class).single());
    }

    private int count(String table) {
        return jdbc.sql("SELECT COUNT(*) FROM " + table + " WHERE conversation_id=?")
                .param(conversation).query(Integer.class).single();
    }

    private Result send(UUID id) {
        return send(conversation, id);
    }

    private Result send(long target, UUID id) {
        return service.send(sender, target,
                new Send(id, Type.VOICE, null, null, List.of(Long.toString(file))));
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
