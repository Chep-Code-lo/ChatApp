package com.example.chatapp.auth;

import static org.junit.jupiter.api.Assertions.*;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.boot.SpringApplication;
import org.springframework.core.env.MapPropertySource;

import com.example.chatapp.ChatAppApplication;
import com.example.chatapp.auth.entity.OtpPurpose;
import com.example.chatapp.auth.service.OtpService;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

// Run explicitly with -Dtest=OtpFlowIT on a fresh, disposable schema only.
@EnabledIfEnvironmentVariable(named = "OTP_IT_URL",
        matches = "jdbc:mysql://127[.]0[.]0[.]1:[0-9]+/otp_it_[0-9]+[?]connectionTimeZone=UTC")
class OtpFlowIT {
    private static final String EMAIL = "test@example.invalid";
    private static final String PHONE = "0901234567";
    private final HttpClient client = HttpClient.newHttpClient();
    private final JsonMapper json = JsonMapper.builder().build();
    private final LinkedBlockingQueue<Map.Entry<OtpPurpose, String>> inbox = new LinkedBlockingQueue<>(4);
    private String base;

    @Test
    void registerResendVerifyAndReset() throws Exception {
        var app = new SpringApplication(ChatAppApplication.class);
        app.addInitializers(context -> {
            context.getEnvironment().getPropertySources().addFirst(new MapPropertySource("otp-it", Map.of(
                    "spring.datasource.url", System.getenv("OTP_IT_URL"),
                    "server.address", "127.0.0.1", "server.port", "0",
                    "otp.smtp.host", "false", "spring.jpa.hibernate.ddl-auto", "validate")));
            OtpService.MailQueue capture = (email, purpose, code) -> {
                assertEquals(EMAIL, email);
                inbox.add(Map.entry(purpose, code));
            };
            context.getBeanFactory().registerSingleton("testInbox", capture);
        });
        try (var context = app.run()) {
            base = "http://127.0.0.1:" + context.getEnvironment().getRequiredProperty("local.server.port") + "/api/v1/";
            var login = Map.of("phoneNumber", PHONE, "password", "DemoPass9x");
            var registration = post("register", 201, Map.of("phoneNumber", PHONE, "email", EMAIL,
                    "password", login.get("password"), "displayName", "Demo"));
            var id = registration.path("challengeId").asString();
            assertEquals("REGISTER", registration.path("purpose").asString());
            var ttl = Duration.between(Instant.now(), Instant.parse(registration.path("expiresAt").asString()));
            assertTrue(ttl.toSeconds() > 270 && ttl.toSeconds() <= 300);
            var first = receive(OtpPurpose.REGISTER);
            post("otp/resend", 429, Map.of("challengeId", id));
            assertTrue(inbox.isEmpty());
            // Exercise real cooldowns without changing production limits.
            TimeUnit.SECONDS.sleep(61);
            post("otp/resend", 204, Map.of("challengeId", id));
            var second = receive(OtpPurpose.REGISTER);
            assertFalse(first.equals(second));
            post("otp/verify", 200, Map.of("challengeId", id, "code", second));
            var session = post("login", 200, login);
            var access = session.path("accessToken").asString();
            assertEquals("vi", get("users/me/settings", 200, access).path("appLanguage").asString());
            TimeUnit.SECONDS.sleep(61);
            var forgot = post("password/forgot", 202, Map.of("phoneNumber", PHONE));
            assertEquals("RESET_PASSWORD", forgot.path("purpose").asString());
            var verified = post("otp/verify", 200, Map.of("challengeId", forgot.path("challengeId").asString(),
                    "code", receive(OtpPurpose.RESET_PASSWORD)));
            post("password/reset", 204, Map.of("resetToken", verified.path("resetToken").asString(),
                    "newPassword", "UpdatedPass8x"));
            get("users/me", 401, access);
            post("login", 200, Map.of("phoneNumber", PHONE, "password", "UpdatedPass8x"));
        }
    }

    private String receive(OtpPurpose purpose) throws InterruptedException {
        var mail = inbox.poll(3, TimeUnit.SECONDS);
        assertNotNull(mail);
        assertEquals(purpose, mail.getKey());
        assertTrue(mail.getValue().matches("[0-9]{6}"));
        return mail.getValue();
    }

    private JsonNode post(String path, int expected, Map<String, String> body) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(base + "auth/" + path))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))), expected);
    }

    private JsonNode get(String path, int expected, String access) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(base + path))
                .header("Authorization", "Bearer " + access).GET(), expected);
    }

    private JsonNode send(HttpRequest.Builder request, int expected) throws Exception {
        var response = client.send(request.timeout(Duration.ofSeconds(30)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertEquals(expected, response.statusCode(), response.uri().getPath());
        return response.body().isBlank() ? json.createObjectNode() : json.readTree(response.body());
    }
}
