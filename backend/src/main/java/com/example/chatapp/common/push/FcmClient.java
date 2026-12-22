package com.example.chatapp.common.push;

import com.google.auth.oauth2.AccessToken;
import com.google.auth.oauth2.ServiceAccountCredentials;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
@EnableConfigurationProperties(PushProperties.class)
public class FcmClient {
    public enum Outcome { SENT, UNREGISTERED, INVALID, AUTH, FORBIDDEN, QUOTA, TRANSIENT, REJECTED }
    public record Result(Outcome outcome, long retryAfterSeconds) {
        public boolean retryable() { return outcome == Outcome.QUOTA || outcome == Outcome.TRANSIENT; }
    }

    private final JsonMapper json;
    private final String account;
    private final HttpClient http;
    private final PushProperties config;
    private record Grant(URI endpoint, AccessToken token) {}
    private FutureTask<Grant> refresh;
    private Grant current;

    public FcmClient(JsonMapper json, @Value("${FCM_SERVICE_ACCOUNT:}") String account, PushProperties config) {
        this.json = json;
        this.account = account;
        this.config = config;
        http = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(config.connectTimeoutMs())).build();
    }

    public boolean enabled() { return !account.isBlank(); }

    public Result send(String device, Map<String, String> data, Map<String, String> android)
            throws IOException, InterruptedException {
        var message = Map.of("token", device, "android", android, "data", data);
        byte[] body = json.writeValueAsBytes(Map.of("message", message));
        Grant grant = token(null);
        Result result = post(grant, body);
        if (result.outcome() == Outcome.AUTH) result = post(token(grant), body);
        return result;
    }

    private Result post(Grant grant, byte[] body) throws IOException, InterruptedException {
        var request = HttpRequest.newBuilder(grant.endpoint()).timeout(Duration.ofMillis(config.requestTimeoutMs()))
                .header("Authorization", "Bearer " + grant.token().getTokenValue())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        return classify(response.statusCode(), response.body(), response.headers().firstValue("Retry-After").orElse(""));
    }

    Result classify(int status, String body, String retryAfter) {
        if (status / 100 == 2) return new Result(Outcome.SENT, 0);
        String code = "";
        try {
            var error = json.readTree(body);
            if (error != null) for (var detail : error.path("error").path("details")) {
                if ("type.googleapis.com/google.firebase.fcm.v1.FcmError".equals(detail.path("@type").asString(""))) {
                    code = detail.path("errorCode").asString("");
                    break;
                }
            }
        } catch (JacksonException malformed) {
            // Proxies may return HTML. A bare 404 is never evidence of an expired device.
        }
        Outcome outcome = switch (status) {
            case 400 -> Outcome.INVALID;
            case 401 -> "THIRD_PARTY_AUTH_ERROR".equals(code) ? Outcome.FORBIDDEN : Outcome.AUTH;
            case 403 -> Outcome.FORBIDDEN;
            case 404 -> "UNREGISTERED".equals(code) ? Outcome.UNREGISTERED : Outcome.REJECTED;
            case 429 -> Outcome.QUOTA;
            default -> status >= 500 || status == 408 ? Outcome.TRANSIENT : Outcome.REJECTED;
        };
        return new Result(outcome, Math.max(outcome == Outcome.QUOTA ? 60 : 0, retrySeconds(retryAfter)));
    }

    private static long retrySeconds(String header) {
        try {
            return Math.max(0, Long.parseLong(header.trim()));
        } catch (NumberFormatException ignored) {
            try {
                var date = ZonedDateTime.parse(header, DateTimeFormatter.RFC_1123_DATE_TIME);
                return Math.max(0, date.toEpochSecond() - Instant.now().getEpochSecond());
            } catch (DateTimeParseException invalid) {
                return 0;
            }
        }
    }

    // Concurrent 401s for the same grant share one refresh. Never queue another while it is running.
    private Grant token(Grant rejected) throws IOException, InterruptedException {
        FutureTask<Grant> task;
        synchronized (this) {
            if (current == rejected) current = null;
            if (current != null && current.token().getExpirationTime().toInstant().isAfter(Instant.now().plusSeconds(60))) {
                return current;
            }
            if (refresh == null) {
                refresh = new FutureTask<>(this::loadGrant);
                Thread.startVirtualThread(refresh);
            }
            task = refresh;
        }
        try {
            Grant grant = task.get(config.oauthTimeoutMs(), TimeUnit.MILLISECONDS);
            synchronized (this) {
                if (refresh == task) {
                    current = grant;
                    refresh = null;
                }
            }
            return grant;
        } catch (TimeoutException timeout) {
            throw new java.net.http.HttpTimeoutException("FCM OAuth deadline exceeded");
        } catch (ExecutionException failure) {
            synchronized (this) { if (refresh == task) refresh = null; }
            throw new IOException("FCM OAuth unavailable", failure.getCause());
        }
    }

    private Grant loadGrant() throws IOException {
        try (var input = Files.newInputStream(Path.of(account))) {
            var credentials = ServiceAccountCredentials.fromStream(input).toBuilder()
                    .setTokenServerUri(URI.create("https://oauth2.googleapis.com/token"))
                    .setScopes(List.of("https://www.googleapis.com/auth/firebase.messaging"))
                    .setDefaultRetriesEnabled(false).build();
            String project = credentials.getProjectId();
            if (project == null || !project.matches("[a-zA-Z0-9-]+")) throw new IOException("Invalid project");
            return new Grant(URI.create("https://fcm.googleapis.com/v1/projects/" + project + "/messages:send"),
                    credentials.refreshAccessToken());
        }
    }

    @PreDestroy
    synchronized void close() {
        if (refresh != null) refresh.cancel(true);
        http.shutdownNow();
    }
}
