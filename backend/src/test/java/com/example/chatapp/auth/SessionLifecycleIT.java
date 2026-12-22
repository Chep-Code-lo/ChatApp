package com.example.chatapp.auth;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.*;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.AuthenticationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.chatapp.ChatAppApplication;
import com.example.chatapp.auth.dto.AuthDto.RefreshTokenResponse;
import com.example.chatapp.auth.dto.PasswordDto.ResetPasswordRequest;
import com.example.chatapp.auth.dto.OtpDto.VerifyOtpRequest;
import com.example.chatapp.auth.service.OtpService;
import com.example.chatapp.auth.service.PasswordService;
import com.example.chatapp.auth.service.SessionService;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.user.dto.DeviceDto.RegisterDeviceRequest;
import com.example.chatapp.user.service.UserDeviceService;

// Requires the integrated /ws handler and a fresh disposable MySQL schema.
@EnabledIfEnvironmentVariable(named = "OTP_IT_URL",
        matches = "jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/otp_it_[0-9]+[?]connectionTimeZone=UTC")
class SessionLifecycleIT {
    private final HttpClient http = HttpClient.newHttpClient();
    private URI endpoint;
    private SessionService sessions;
    private UserDeviceService devices;
    private JdbcTemplate db;

    @Test
    void revocationAndConcurrentRequests() throws Exception {
        var mail = new LinkedBlockingQueue<String>(1);
        var app = new SpringApplication(ChatAppApplication.class);
        app.addInitializers(ctx -> {
            ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("isolated", Map.of(
                    "spring.datasource.url", System.getenv("OTP_IT_URL"), "spring.flyway.enabled", "false",
                    "server.address", "127.0.0.1", "server.port", "0", "otp.smtp.host", "false",
                    "spring.jpa.hibernate.ddl-auto", "validate")));
            OtpService.MailQueue capture = (email, purpose, code) -> mail.add(code);
            ctx.getBeanFactory().registerSingleton("testMail", capture);
        });
        try (var ctx = app.run()) {
            endpoint = URI.create("ws://127.0.0.1:" + ctx.getEnvironment().getRequiredProperty("local.server.port") + "/ws");
            db = ctx.getBean(JdbcTemplate.class);
            sessions = ctx.getBean(SessionService.class);
            devices = ctx.getBean(UserDeviceService.class);
            var passwords = ctx.getBean(PasswordService.class);
            var otp = ctx.getBean(OtpService.class);
            var tx = new TransactionTemplate(ctx.getBean(PlatformTransactionManager.class));
            assertEquals(0, count("SELECT COUNT(*) FROM users"));
            var encoder = new org.springframework.security.crypto.argon2.Argon2PasswordEncoder(16, 32, 1, 65536, 3);
            db.update("""
                    INSERT INTO users(id,phone_number,email,password_hash,display_name,status)
                    VALUES (1,'+84901234567','demo@example.invalid',?,'Test','ACTIVE')
                    """, encoder.encode("InitialPass9"));

            var a = sessions.create(1);
            var b = sessions.create(1);
            var aClosed = connect(a);
            var bClosed = connect(b);
            var profile = ctx.getBean(com.example.chatapp.user.service.UserService.class);
            var actor = sessions.verify(a.accessToken());
            db.update("""
                    INSERT INTO files(id,owner_id,kind,original_name,mime_type,size_bytes,storage_key)
                    VALUES (1,1,'IMAGE','demo.png','image/png',100,'upload-avatar-test.bin')
                    """);
            profile.setAvatar(actor, "1");
            assertEquals("1", profile.me(actor).avatarFileId());
            assertEquals(1, count("SELECT COUNT(*) FROM files WHERE id=1 AND status='ATTACHED'"));
            profile.removeAvatar(actor);
            assertNull(profile.me(actor).avatarFileId());
            assertEquals(0, count("SELECT COUNT(*) FROM files WHERE id=1"));
            tx.executeWithoutResult(status -> {
                sessions.logout(b.refreshToken());
                status.setRollbackOnly();
            });
            assertEquals(2, deviceCount());
            assertFalse(bClosed.isDone());
            sessions.logout(b.refreshToken());
            closed(bClosed);
            assertEquals(1, deviceCount());
            assertFalse(aClosed.isDone());

            var replay = sessions.create(1);
            var replayClosed = connect(replay);
            race(() -> sessions.refresh(replay.refreshToken()), "UNAUTHORIZED");
            closed(replayClosed);
            assertEquals(1, deviceCount());
            assertThrows(AuthenticationException.class, () -> sessions.verify(replay.accessToken()));

            var otherClosed = connect(sessions.create(1));
            var owner = sessions.verify(a.accessToken());
            race(() -> passwords.change(owner, "InitialPass9", "ChangedPass8"), "INVALID_CURRENT_PASSWORD");
            closed(otherClosed);
            assertFalse(aClosed.isDone());
            assertEquals(1, deviceCount());
            assertEquals(owner, sessions.verify(a.accessToken()));

            var forgot = otp.forgot("0901234567", "192.0.2.1");
            var verify = new VerifyOtpRequest(forgot.challengeId().toString(), mail.poll(5, TimeUnit.SECONDS));
            var token = new java.util.concurrent.atomic.AtomicReference<String>();
            race(() -> token.set(otp.verify(verify).orElseThrow().resetToken()), "OTP_INVALID");
            var reset = new ResetPasswordRequest(token.get(), "ResetPass8");
            race(() -> passwords.reset(reset), "OTP_INVALID");
            closed(aClosed);
            assertEquals(0, deviceCount());

            var last = sessions.create(1);
            var lastClosed = connect(last);
            db.update("UPDATE users SET status='DISABLED' WHERE id=1");
            assertThrows(AuthenticationException.class, () -> sessions.verify(last.accessToken()));
            assertThrows(ApiException.class, () -> sessions.refresh(last.refreshToken()));
            closed(lastClosed);
            assertEquals(0, deviceCount());
            assertEquals(0, count("SELECT COUNT(*) FROM auth_sessions WHERE revoked_at IS NULL"));
        }
    }

    private int count(String sql) {
        return db.queryForObject(sql, Integer.class);
    }

    private int deviceCount() {
        return count("SELECT COUNT(*) FROM user_devices WHERE user_id=1");
    }

    private CompletableFuture<Integer> connect(RefreshTokenResponse pair) throws Exception {
        var owner = sessions.verify(pair.accessToken());
        devices.register(owner, UUID.randomUUID(), new RegisterDeviceRequest("ANDROID", UUID.randomUUID().toString()));
        var closed = new CompletableFuture<Integer>();
        var ready = new CompletableFuture<Void>();
        var socket = http.newWebSocketBuilder().header("Authorization", "Bearer " + pair.accessToken())
                .buildAsync(endpoint, new WebSocket.Listener() {
                    @Override
                    public CompletionStage<?> onText(WebSocket ws, CharSequence text, boolean last) {
                        if (text.toString().contains("auth.refreshed")) ready.complete(null);
                        ws.request(1);
                        return null;
                    }

                    @Override
                    public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
                        closed.complete(code);
                        return null;
                    }
                }).get(10, TimeUnit.SECONDS);
        socket.sendText("""
                {"type":"auth.refresh","data":{"accessToken":"%s"}}
                """.formatted(pair.accessToken()), true).join();
        ready.get(10, TimeUnit.SECONDS);
        return closed;
    }

    private void closed(CompletableFuture<Integer> result) throws Exception {
        assertEquals(4401, result.get(20, TimeUnit.SECONDS));
    }

    private void race(Runnable action, String expectedError) throws Exception {
        var barrier = new CyclicBarrier(2);
        Callable<String> call = () -> {
            barrier.await(10, TimeUnit.SECONDS);
            try {
                action.run();
                return "OK";
            } catch (ApiException error) {
                return error.getCode();
            }
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var first = pool.submit(call);
            var second = pool.submit(call);
            var results = List.of(first.get(30, TimeUnit.SECONDS), second.get(30, TimeUnit.SECONDS));
            assertTrue(results.contains("OK") && results.contains(expectedError), results.toString());
        }
    }
}
