package com.example.chatapp.ai.provider;

import static org.junit.jupiter.api.Assertions.*;

import com.example.chatapp.ai.config.AiProperties;
import com.example.chatapp.common.exception.ApiException;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class OpenAiCompatibleProviderTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String GOOD = "{\"result\":\"ok\"}";
    private static final Consumer<JsonNode> VALIDATE = body -> {
        if (!body.path("result").isString()) throw new IllegalArgumentException("missing result");
    };
    private static final String SCOPE = "chat-1:consent-v2";
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<String> path = new AtomicReference<>();
    private final AtomicReference<JsonNode> payload = new AtomicReference<>();
    private final CountDownLatch arrived = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final MockEnvironment env = new MockEnvironment();
    private HttpServer server;
    private volatile int status = 200;
    private volatile String response = chat(GOOD);
    private volatile boolean stall;
    private volatile boolean authenticated;

    @BeforeEach
    void setup() throws IOException {
        env.getPropertySources().addLast(new ResourcePropertySource("classpath:application.properties"));
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                calls.incrementAndGet();
                path.set(exchange.getRequestURI().getPath());
                authenticated = "Bearer local-test-key".equals(exchange.getRequestHeaders().getFirst("Authorization"));
                payload.set(JSON.readTree(exchange.getRequestBody()));
                arrived.countDown();
                byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
                int code = "missing".equals(payload.get().path("model").asString()) ? 404 : status;
                exchange.getResponseHeaders().set("Retry-After", "15");
                exchange.sendResponseHeaders(code, bytes.length);
                if (stall) {
                    try {
                        release.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                }
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        env.setProperty("AI_BASE_URL", "http://127.0.0.1:" + server.getAddress().getPort() + "/gateway/v1/");
        env.setProperty("AI_ENABLED", "true");
        env.setProperty("AI_MODEL", "configured");
        env.setProperty("AI_API_KEY", "local-test-key");
    }

    @AfterEach
    void stop() {
        release.countDown();
        server.stop(0);
    }

    private AiProperties settings() {
        return Binder.get(env).bind("app.ai", AiProperties.class).get();
    }

    private OpenAiCompatibleProvider provider() {
        return new OpenAiCompatibleProvider(settings(), JSON, new AiQuota(settings(), new TestUsage(), Long.MAX_VALUE));
    }

    private static String chat(String content) {
        return JSON.writeValueAsString(Map.of("choices", List.of(Map.of("finish_reason", "stop",
                "message", Map.of("content", content))), "usage", Map.of("total_tokens", 9)));
    }

    private static AiProvider.Result call(AiProvider provider, long user, String scope, boolean refresh) {
        return provider.call(user, "WRITING", scope, "Rewrite.", Map.of("draft", "Hello!"), refresh, VALIDATE);
    }

    private static AiProvider.Result call(AiProvider provider) {
        return call(provider, 12, SCOPE, false);
    }

    private static ApiException error(String code, Executable work) {
        ApiException failure = assertThrows(ApiException.class, work);
        assertEquals(code, failure.getCode());
        assertFalse(failure.getMessage().contains("local-test-key"));
        return failure;
    }

    @Test
    void definiteRejectionRefundsTokensButStillCountsRequests() {
        var store = new TestUsage();
        var quota = new AiQuota(settings(), store, 5000);
        status = 404;
        try (var client = new OpenAiCompatibleProvider(settings(), JSON, quota)) {
            error("AI_PROVIDER_UNAVAILABLE", () -> call(client));
            assertEquals(0, store.usage(0).tokens());
            assertEquals(0, store.usage(12).tokens());
            assertEquals(1, store.usage(12).requests());
            assertEquals(1, store.usage(12).minuteRequests());
        }
        status = 503;
        try (var client = new OpenAiCompatibleProvider(settings(), JSON, quota)) {
            error("AI_PROVIDER_UNAVAILABLE", () -> call(client));
            assertTrue(store.usage(12).tokens() > 0);
            assertEquals(store.usage(12).tokens(), store.usage(0).tokens());
        }
    }

    @Test
    void globalReservationsSurviveNewProviderInstancesAndReconcileUsage() {
        var store = new TestUsage();
        int charge = settings().maxOutputTokens() + 20;
        var first = new AiQuota(settings(), store, charge + 5L);
        var second = new AiQuota(settings(), store, charge + 5L);
        var pending = first.reserve(11, 20);
        error("AI_BUDGET_EXCEEDED", () -> second.reserve(12, 20));
        pending.settle(5);
        second.reserve(12, 20);
        error("AI_BUDGET_EXCEEDED", () -> first.reserve(13, 20));
    }

    @Test
    void springBindsConfigurationAndStartsWithoutProviderCredentials() {
        var defaults = env.getPropertySources().get("class path resource [application.properties]");
        assertNotNull(defaults);
        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().getPropertySources().addLast(defaults))
                .withPropertyValues("AI_ENABLED=false", "AI_MODEL=", "AI_API_KEY=", "AI_BASE_URL=")
                .withBean(JsonMapper.class, () -> JSON)
                .withBean(AiQuota.Store.class, TestUsage::new)
                .withUserConfiguration(OpenAiCompatibleProvider.class, AiQuota.class)
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertFalse(context.getBean(AiProvider.class).configured());
                    assertFalse(context.getBean(AiProvider.class).enabled("SUMMARY"));
                    assertEquals(0, calls.get());
                });
    }

    @Test
    void disabledMissingConfigAndUntrustedUrlsDoNotCallNetwork() {
        env.setProperty("AI_ENABLED", "false");
        env.setProperty("AI_BASE_URL", "invalid url");
        try (var client = provider()) {
            assertFalse(client.configured());
            error("AI_DISABLED", () -> call(client));
        }
        env.setProperty("AI_ENABLED", "true");
        for (String url : List.of("", "https://user:secret@localhost", "http://example.test/v1", "https://localhost?q=1")) {
            env.setProperty("AI_BASE_URL", url);
            try (var client = provider()) {
                error("AI_NOT_CONFIGURED", () -> call(client));
            }
        }
        env.setProperty("AI_WRITING_ENABLED", "false");
        try (var client = provider()) {
            assertTrue(client.enabled("SUMMARY"));
            assertFalse(client.enabled("bad"));
            error("AI_DISABLED", () -> call(client));
        }
        assertEquals(0, calls.get());
        assertFalse(settings().toString().contains("local-test-key"));
    }

    @Test
    void chatKeepsDataSeparateAndCacheIsScopedByOwnerAndConsent() {
        try (var client = provider()) {
            var first = call(client);
            assertFalse(first.cached());
            assertEquals("ok", first.body().path("result").asString());
            assertFalse(first.toString().contains("result"));
            assertTrue(authenticated);
            assertEquals("/gateway/v1/chat/completions", path.get());
            var body = payload.get();
            assertEquals("configured", body.path("model").asString());
            assertEquals("system", body.at("/messages/0/role").asString());
            assertFalse(body.at("/messages/0/content").asString().contains("Hello!"));
            assertEquals("Hello!", JSON.readTree(body.at("/messages/1/content").asString()).path("draft").asString());
            assertFalse(body.has("temperature"));
            assertEquals(1000, body.path("max_completion_tokens").asInt());
            assertEquals("json_object", body.at("/response_format/type").asString());
            assertTrue(call(client).cached());
            assertFalse(call(client, 13, SCOPE, false).cached());
            assertFalse(call(client, 12, "chat-1:consent-v3", false).cached());
            assertFalse(call(client, 12, SCOPE, true).cached());
            assertEquals(4, calls.get());
        }
    }

    @Test
    void responsesModeAndExplicitFallbackUseTheSameEndpoint() {
        env.setProperty("AI_API_MODE", "RESPONSES");
        env.setProperty("AI_BASE_URL", env.getProperty("AI_BASE_URL").replace("/v1/", ""));
        env.setProperty("AI_MODEL", "missing");
        env.setProperty("AI_FALLBACK_MODEL", "other");
        env.setProperty("AI_TEMPERATURE", "0.2");
        response = JSON.writeValueAsString(Map.of("status", "completed", "output", List.of(
                Map.of("type", "reasoning"), Map.of("type", "message", "content",
                        List.of(Map.of("type", "output_text", "text", GOOD))))));
        try (var client = provider()) {
            assertEquals("ok", call(client).body().path("result").asString());
            assertEquals(2, calls.get());
            assertEquals("/gateway/v1/responses", path.get());
            var body = payload.get();
            assertEquals("other", body.path("model").asString());
            assertEquals(0.2, body.path("temperature").asDouble());
            assertEquals(1000, body.path("max_output_tokens").asInt());
            assertEquals("json_object", body.at("/text/format/type").asString());
            assertFalse(body.path("store").asBoolean());
            assertTrue(body.has("instructions"));
            assertTrue(body.has("input"));
            assertFalse(body.has("messages"));
            response = response.replace("completed", "incomplete");
            error("AI_INVALID_RESPONSE", () -> call(client, 12, SCOPE, true));
        }
    }

    @Test
    void supportsTextOnlyModelsAndLegacyTokenField() {
        env.setProperty("AI_JSON_MODE", "TEXT");
        env.setProperty("AI_COMPLETION_TOKEN_PARAM", "MAX_TOKENS");
        try (var client = provider()) {
            call(client);
            assertFalse(payload.get().has("response_format"));
            assertEquals(1000, payload.get().path("max_tokens").asInt());
        }
    }

    @ParameterizedTest
    @CsvSource({"401,AI_NOT_CONFIGURED", "403,AI_NOT_CONFIGURED", "408,AI_PROVIDER_TIMEOUT",
            "429,AI_RATE_LIMITED", "500,AI_PROVIDER_UNAVAILABLE", "502,AI_PROVIDER_UNAVAILABLE",
            "503,AI_PROVIDER_UNAVAILABLE", "504,AI_PROVIDER_TIMEOUT"})
    void neverReplaysFailedBillableRequests(int code, String expected) {
        status = code;
        env.setProperty("AI_FALLBACK_MODEL", "second");
        try (var client = provider()) {
            var failure = error(expected, () -> call(client));
            if (code == 429) {
                assertEquals(15, ((AiProvider.RateLimited) failure).retryAfter());
                error("AI_PROVIDER_UNAVAILABLE", () -> call(client));
            }
            assertEquals(1, calls.get());
        }
    }

    @Test
    void refusalBeforeFallbackDoesNotDiscloseDataTwice() {
        env.setProperty("AI_MODEL", "missing");
        env.setProperty("AI_FALLBACK_MODEL", "approved");
        var checks = new AtomicInteger();
        try (var client = provider()) {
            error("AI_SOURCE_CHANGED", () -> client.call(12, "WRITING", SCOPE, "Rewrite.",
                    Map.of("text", "Hello"), false, () -> {
                        if (checks.incrementAndGet() == 2) {
                            throw new ApiException(org.springframework.http.HttpStatus.CONFLICT,
                                    "AI_SOURCE_CHANGED", "Source changed");
                        }
                    }, VALIDATE));
            assertEquals(2, checks.get());
            assertEquals(1, calls.get());
        }
    }

    @Test
    void cacheHitsRevalidateBeforeReturningData() {
        try (var client = provider()) {
            call(client);
            error("AI_ACCESS_DENIED", () -> client.call(12, "WRITING", SCOPE, "Rewrite.",
                    Map.of("draft", "Hello!"), false, ignored -> {
                        throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN,
                                "AI_ACCESS_DENIED", "Permission changed");
                    }));
            assertEquals(1, calls.get());
        }
    }

    @Test
    void invalidTruncatedOrUnvalidatedDataNeverGoesIntoCache() {
        for (String invalid : List.of("", "<html>no</html>", chat(""), chat("{}"), chat("{\"result\":false}"),
                chat(GOOD + GOOD), chat(GOOD).replace("stop", "length"), chat("a".repeat(300000)))) {
            try (var client = provider()) {
                response = invalid;
                error("AI_INVALID_RESPONSE", () -> call(client));
                response = chat(GOOD);
                assertFalse(call(client).cached());
            }
        }
    }

    @Test
    void circuitRejectsFurtherCallsAfterFiveFailures() {
        status = 503;
        try (var client = provider()) {
            for (int i = 0; i < 8; i++) error("AI_PROVIDER_UNAVAILABLE", () -> call(client));
            assertEquals(5, calls.get());
        }
    }

    @Test
    void timeoutIncludesBody() {
        stall = true;
        env.setProperty("AI_REQUEST_TIMEOUT_MS", "350");
        try (var client = provider()) {
            assertTimeout(Duration.ofSeconds(2), () -> error("AI_PROVIDER_TIMEOUT", () -> call(client)));
        }
    }

    @Test
    void duplicateInflightRequestsHaveOneLeaderAndOneDisclosure() throws Exception {
        stall = true;
        var start = new CountDownLatch(10);
        var checks = new AtomicInteger();
        try (var client = provider(); var pool = Executors.newFixedThreadPool(10)) {
            var jobs = java.util.stream.IntStream.range(0, 10).mapToObj(i -> pool.submit(() -> {
                start.countDown();
                start.await(5, TimeUnit.SECONDS);
                return client.call(12, "SUMMARY", SCOPE, "Summarize.", Map.of("message", 1), false,
                        checks::incrementAndGet, VALIDATE);
            })).toList();
            assertTrue(arrived.await(3, TimeUnit.SECONDS));
            release.countDown();
            int leaders = 0;
            for (var work : jobs) if (!work.get(3, TimeUnit.SECONDS).cached()) leaders++;
            assertEquals(1, leaders);
            assertEquals(1, calls.get());
            assertEquals(1, checks.get());
        }
    }

    @Test
    void waitingCallerRechecksConsentBeforeSendingAndQueueIsBounded() throws Exception {
        stall = true;
        env.setProperty("AI_MAX_CONCURRENT_REQUESTS", "1");
        env.setProperty("AI_MAX_QUEUE_SIZE", "1");
        AtomicInteger checks = new AtomicInteger();
        try (var client = provider(); var pool = Executors.newFixedThreadPool(2)) {
            var lead = pool.submit(() -> call(client));
            assertTrue(arrived.await(3, TimeUnit.SECONDS));
            AtomicReference<Thread> worker = new AtomicReference<>();
            var waiting = pool.submit(() -> {
                worker.set(Thread.currentThread());
                return error("AI_CONSENT_REQUIRED", () ->
                        client.call(10, "RAG", SCOPE, "Answer.", List.of(), false, () -> {
                            checks.incrementAndGet();
                            throw new ApiException(org.springframework.http.HttpStatus.FORBIDDEN,
                                    "AI_CONSENT_REQUIRED", "Disabled");
                        }, VALIDATE));
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2);
            while ((worker.get() == null || worker.get().getState() != Thread.State.TIMED_WAITING)
                    && System.nanoTime() < deadline) Thread.sleep(10);
            assertEquals(0, checks.get());
            error("AI_PROVIDER_UNAVAILABLE", () -> call(client, 99, "other", false));
            release.countDown();
            assertFalse(lead.get(3, TimeUnit.SECONDS).cached());
            assertNotNull(waiting.get(3, TimeUnit.SECONDS));
            assertEquals(1, checks.get());
            assertEquals(1, calls.get());
        }
    }

    @Test
    void cacheSizeExpiryBudgetAndQuotaAreEnforced() throws Exception {
        env.setProperty("AI_CACHE_MAX_ENTRIES", "1");
        env.setProperty("AI_CACHE_TTL_SECONDS", "1");
        env.setProperty("AI_RATE_LIMIT_PER_DAY", "3");
        try (var client = provider()) {
            assertFalse(call(client).cached());
            assertTrue(call(client).cached());
            assertFalse(call(client, 42, SCOPE, false).cached());
            assertFalse(call(client).cached());
            Thread.sleep(1050);
            assertFalse(call(client).cached());
            assertTrue(call(client).cached());
            error("AI_RATE_LIMITED", () -> call(client, 12, SCOPE, true));
            assertEquals(4, calls.get());
        }
        env.setProperty("AI_DAILY_TOKEN_BUDGET", "100");
        try (var client = provider()) {
            error("AI_BUDGET_EXCEEDED", () -> call(client));
        }
        env.setProperty("AI_MAX_INPUT_TOKENS", "128");
        try (var client = provider()) {
            error("AI_BUDGET_EXCEEDED", () -> call(client));
        }
        assertEquals(4, calls.get());
    }

    @Test
    void refusesProviderIoWhileDatabaseTransactionIsActive() {
        try (var client = provider()) {
            TransactionSynchronizationManager.setActualTransactionActive(true);
            try {
                assertThrows(IllegalStateException.class, () -> call(client));
            } finally {
                TransactionSynchronizationManager.clear();
            }
            assertEquals(0, calls.get());
        }
    }
}
