package com.example.chatapp.translation.service;

import static com.example.chatapp.translation.service.TranslationProvider.unavailable;

import jakarta.annotation.PreDestroy;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/** A configured LibreTranslate-compatible endpoint. There is no public fallback. */
@Component
public class HttpTranslationProvider implements TranslationProvider, AutoCloseable {
    private static final int MAX_RESPONSE_BYTES = 128 * 1024;
    private static final int FAILURE_LIMIT = 5;
    private static final long COOLDOWN_NANOS = Duration.ofSeconds(30).toNanos();
    private final Semaphore slots = new Semaphore(8);
    private final JsonMapper json;
    private final URI endpoint;
    private final String key;
    private final Duration timeout;
    private final HttpClient client;
    private int failures;
    private long openUntil;

    @Autowired
    public HttpTranslationProvider(JsonMapper json, @Value("${TRANSLATION_URL:}") String url,
                                   @Value("${TRANSLATION_API_KEY:}") String key) {
        this(json, url, key, Duration.ofSeconds(5));
    }

    HttpTranslationProvider(JsonMapper json, String url, String key, Duration timeout) {
        this.json = json;
        this.endpoint = url.isBlank() ? null : URI.create(url.trim());
        this.key = key;
        this.timeout = timeout;
        this.client = endpoint == null ? null : HttpClient.newBuilder().connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public Result translate(String originalText, String targetLanguage) {
        if (client == null || !slots.tryAcquire()) throw unavailable();
        try {
            checkCircuit();
            try {
                Result result = send(originalText, targetLanguage);
                recordOutcome(true);
                return result;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw unavailable();
            } catch (ExecutionException | TimeoutException | JacksonException | IllegalArgumentException failure) {
                recordOutcome(false);
                throw unavailable();
            }
        } finally {
            slots.release();
        }
    }

    private Result send(String text, String target)
            throws InterruptedException, ExecutionException, TimeoutException {
        long deadline = System.nanoTime() + timeout.toNanos();
        var fields = new HashMap<String, String>();
        fields.put("q", text);
        fields.put("source", "auto");
        fields.put("target", target);
        fields.put("format", "text");
        if (!key.isBlank()) fields.put("api_key", key);
        var request = HttpRequest.newBuilder(endpoint)
                .timeout(timeout).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(fields))).build();

        // One retry for transient server errors, sharing a single deadline including the body.
        for (int attempt = 0; attempt < 2; attempt++) {
            var buffer = new ByteArrayOutputStream();
            var response = client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArrayConsumer(
                    chunk -> chunk.ifPresent(bytes -> {
                        if (bytes.length > MAX_RESPONSE_BYTES - buffer.size()) {
                            throw new IllegalArgumentException("Response too large");
                        }
                        buffer.writeBytes(bytes);
                    })));
            int status;
            try {
                status = response.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS).statusCode();
            } finally {
                if (!response.isDone()) response.cancel(true);
            }
            if (status == 200) return parse(buffer.toByteArray());
            if (status < 500 || deadline - System.nanoTime() <= 0) break;
        }
        throw new IllegalArgumentException("Translation request failed");
    }

    private Result parse(byte[] body) {
        var root = json.readTree(body);
        var translated = root.path("translatedText");
        if (!translated.isString() || translated.asString().isBlank()
                || translated.asString().getBytes(StandardCharsets.UTF_8).length > 65535) {
            throw new IllegalArgumentException("Invalid translation");
        }
        var detected = root.path("detectedLanguage").path("language");
        String source = detected.isString() ? detected.asString() : null;
        if (!TranslationService.validCode(source)) source = null;
        return new Result(source, translated.asString(), "libretranslate-compatible");
    }

    private synchronized void checkCircuit() {
        if (failures < FAILURE_LIMIT) return;
        if (openUntil - System.nanoTime() > 0) throw unavailable();
        // After cooldown admit one probe. Success closes the circuit.
        openUntil = System.nanoTime() + COOLDOWN_NANOS;
    }

    private synchronized void recordOutcome(boolean success) {
        if (success) {
            failures = 0;
        } else if (++failures >= FAILURE_LIMIT) {
            openUntil = System.nanoTime() + COOLDOWN_NANOS;
        }
    }

    @Override
    @PreDestroy
    public void close() {
        if (client != null) client.shutdownNow();
    }
}
