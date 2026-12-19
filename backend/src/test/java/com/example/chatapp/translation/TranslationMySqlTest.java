package com.example.chatapp.translation;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.translation.repository.TranslationRepository;
import com.example.chatapp.translation.service.TranslationProvider;
import com.example.chatapp.translation.service.TranslationService;
import com.example.chatapp.user.entity.Language;
import com.example.chatapp.user.repository.LanguageRepository;
import jakarta.persistence.EntityManagerFactory;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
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
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

// Only run against the same disposable schema as the chat integration tests.
@EnabledIfEnvironmentVariable(named = "CHAT_SEND_TEST_DB_URL", matches = ".+")
@SpringJUnitConfig(TranslationMySqlTest.Config.class)
class TranslationMySqlTest {
    @TestConfiguration(proxyBeanMethods = false)
    @EnableTransactionManagement
    @EnableJpaRepositories(basePackageClasses = LanguageRepository.class)
    @Import({TranslationService.class, TranslationRepository.class})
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
            factory.setPackagesToScan(Language.class.getPackageName());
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

        @Bean
        TranslationProvider provider() {
            return mock(TranslationProvider.class);
        }
    }

    @Autowired private JdbcClient jdbc;
    @Autowired private TranslationService service;
    @Autowired private TranslationRepository repository;
    @Autowired private TranslationProvider provider;
    @Autowired private JpaTransactionManager transactions;
    private long sender, peer, group, message;

    @BeforeEach
    void setup() {
        reset(provider);
        sender = user();
        peer = user();
        group = insert("INSERT INTO conversations(type,title,created_by) VALUES ('GROUP','translation',?)", sender);
        jdbc.sql("INSERT INTO conversation_members(conversation_id,user_id) VALUES (?,?),(?,?)")
                .params(group, sender, group, peer).update();
        message = insert("""
                INSERT INTO messages(conversation_id,sender_id,client_message_id,type,original_text)
                VALUES (?,?,?,'TEXT','Hello')
                """, group, sender, UUID.randomUUID().toString());
    }

    @Test
    void pagesThroughSeededLanguages() {
        var first = service.languages(null, 2);
        assertTrue(first.hasMore());
        assertEquals(2, first.items().size());
        assertEquals(first.items().getLast().code(), first.nextCursor());
        var rest = service.languages(first.nextCursor(), 100);
        assertFalse(rest.hasMore());
        assertTrue(rest.items().stream().allMatch(item -> item.code().compareTo(first.nextCursor()) > 0));
        assertTrue(rest.items().stream().anyMatch(item -> "vi".equals(item.code())));
    }

    @Test
    void validatesMembershipTypeAndLanguageBeforeCallingProvider() {
        long image = insert("""
                INSERT INTO messages(conversation_id,sender_id,client_message_id,type,original_text)
                VALUES (?,?,?,'IMAGE','Hello')
                """, group, sender, UUID.randomUUID().toString());
        assertCode("NOT_FOUND", () -> service.translate(user(), message, "vi"));
        assertCode("NOT_FOUND", () -> service.get(peer, message, "vi"));
        assertCode("VALIDATION_ERROR", () -> service.translate(peer, image, "vi"));
        assertCode("VALIDATION_ERROR", () -> service.translate(peer, message, "xx"));
        assertCode("VALIDATION_ERROR", () -> service.translate(peer, message, "VI"));
        assertThrows(IllegalTransactionStateException.class, () -> new TransactionTemplate(transactions)
                .execute(status -> service.translate(peer, message, "vi")));
        verifyNoInteractions(provider);
    }

    @Test
    void simultaneousRequestsShareOneCallAndNeverReplaceTheFirstResult() throws Exception {
        var start = new CyclicBarrier(2);
        when(provider.translate("Hello", "vi")).thenAnswer(call -> {
            assertFalse(TransactionSynchronizationManager.isActualTransactionActive());
            assertTrue(TransactionSynchronizationManager.getResourceMap().isEmpty());
            return new TranslationProvider.Result("en", "Xin chào", "test");
        });
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return service.translate(peer, message, "vi");
            });
            var second = pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return service.translate(sender, message, "vi");
            });
            assertEquals(first.get(8, TimeUnit.SECONDS), second.get(8, TimeUnit.SECONDS));
        }
        repository.saveIfVisible(sender, message, "vi", "en", "Overwrite", "another");
        assertEquals("Xin chào", service.translate(peer, message, "vi").translatedText());
        assertEquals("Xin chào", service.get(sender, message, "vi").translatedText());
        assertEquals(1, stored());
        removePeer();
        assertCode("NOT_FOUND", () -> service.get(peer, message, "vi"));
        assertCode("NOT_FOUND", () -> service.translate(peer, message, "vi"));
        verify(provider, times(1)).translate("Hello", "vi");
    }

    @Test
    void neitherProviderFailureNorRemovalDuringCallPersistsAResult() {
        when(provider.translate("Hello", "vi")).thenThrow(TranslationProvider.unavailable())
                .thenAnswer(call -> {
                    removePeer();
                    return new TranslationProvider.Result(null, "Xin chào", "test");
                });
        assertCode("UPSTREAM_UNAVAILABLE", () -> service.translate(peer, message, "vi"));
        assertEquals(0, stored());
        assertCode("NOT_FOUND", () -> service.translate(peer, message, "vi"));
        assertEquals(0, stored());
        verify(provider, times(2)).translate("Hello", "vi");
    }

    private int stored() {
        return jdbc.sql("SELECT COUNT(*) FROM message_translations WHERE message_id=?")
                .param(message).query(Integer.class).single();
    }

    private void removePeer() {
        jdbc.sql("""
                UPDATE conversation_members SET left_at=CURRENT_TIMESTAMP(3),left_reason='REMOVED'
                WHERE conversation_id=? AND user_id=?
                """).params(group, peer).update();
    }

    private long user() {
        var uuid = UUID.randomUUID();
        return insert("""
                INSERT INTO users(phone_number,email,password_hash,display_name,status)
                VALUES (?,?,'fixture','test','ACTIVE')
                """, "+84" + String.format("%09d", Math.floorMod(uuid.getLeastSignificantBits(), 1000000000L)),
                uuid + "@example.invalid");
    }

    private long insert(String sql, Object... args) {
        var key = new GeneratedKeyHolder();
        jdbc.sql(sql).params(args).update(key);
        return key.getKey().longValue();
    }

    private static void assertCode(String expected, Runnable call) {
        assertEquals(expected, assertThrows(ApiException.class, call::run).getCode());
    }
}
