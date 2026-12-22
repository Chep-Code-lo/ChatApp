package com.example.chatapp.translation.service;

import static org.junit.jupiter.api.Assertions.*;

import com.example.chatapp.common.exception.ApiException;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class HttpTranslationProviderTest {
    private final JsonMapper json = JsonMapper.builder().build();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicReference<JsonNode> request = new AtomicReference<>();
    private final AtomicReference<String> authorization = new AtomicReference<>();
    private final CountDownLatch releaseBody = new CountDownLatch(1);
    private HttpServer server;
    private String url;
    private volatile String response = """
            {"translatedText":"Xin chào","detectedLanguage":{"language":"en","confidence":91}}
            """;
    private volatile int errors;
    private volatile boolean stall;

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/translate", exchange -> {
            try (exchange) {
                int call = calls.incrementAndGet();
                authorization.set(exchange.getRequestHeaders().getFirst("Authorization"));
                request.set(json.readTree(exchange.getRequestBody()));
                byte[] body = response.getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(call <= errors ? 503 : 200, body.length);
                if (stall) {
                    try {
                        releaseBody.await(3, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                }
                exchange.getResponseBody().write(body);
            }
        });
        server.start();
        url = "http://127.0.0.1:" + server.getAddress().getPort() + "/translate";
    }

    @AfterEach
    void stop() {
        releaseBody.countDown();
        server.stop(0);
    }

    @Test
    void sendsOnlyTextAndProviderParametersAndRetriesTransientErrorsOnce() {
        errors = 1;
        try (var provider = new HttpTranslationProvider(json, url, "test-key")) {
            var result = provider.translate("Hello", "vi");
            assertEquals("Xin chào", result.translatedText());
            assertEquals("en", result.sourceLanguage());
            assertEquals(2, calls.get());
            assertNull(authorization.get());
            assertEquals(json.readTree("""
                    {"q":"Hello","source":"auto","target":"vi","format":"text","api_key":"test-key"}
                    """), request.get());
        }
    }

    @Test
    void failureAndUnconfiguredEndpointReport503() {
        try (var disabled = new HttpTranslationProvider(json, "", "")) {
            assertUnavailable(disabled);
            assertEquals(0, calls.get());
        }
        errors = 5;
        try (var provider = new HttpTranslationProvider(json, url, "")) {
            assertUnavailable(provider);
            assertEquals(2, calls.get());
            assertFalse(request.get().has("api_key"));
        }
    }

    @Test
    void rejectsInvalidResultsAndOpensCircuitAfterRepeatedFailures() {
        try (var provider = new HttpTranslationProvider(json, url, "")) {
            for (String invalid : new String[]{"{}", "not-json", "{\"translatedText\":1}",
                    "{\"translatedText\":\" \"}", "{\"translatedText\":\"" + "a".repeat(65536) + "\"}"}) {
                response = invalid;
                assertUnavailable(provider);
            }
            assertUnavailable(provider);
            assertEquals(5, calls.get());
        }
    }

    @Test
    void deadlineIncludesSlowResponseBody() {
        stall = true;
        try (var provider = new HttpTranslationProvider(json, url, "", Duration.ofMillis(400))) {
            assertTimeout(Duration.ofSeconds(2), () -> assertUnavailable(provider));
        }
    }

    private void assertUnavailable(TranslationProvider provider) {
        var failure = assertThrows(ApiException.class, () -> provider.translate("Hello", "vi"));
        assertEquals(503, failure.getStatus().value());
        assertEquals("UPSTREAM_UNAVAILABLE", failure.getCode());
    }
}
