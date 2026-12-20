package com.example.chatapp.ai.provider;

import static com.example.chatapp.ai.provider.AiHttpClient.cancelled;
import static com.example.chatapp.ai.provider.AiHttpClient.invalid;
import static com.example.chatapp.ai.provider.AiHttpClient.timeout;
import static com.example.chatapp.ai.provider.AiHttpClient.unavailable;
import static com.example.chatapp.ai.provider.AiHttpClient.unconfigured;

import com.example.chatapp.ai.config.AiProperties;
import com.example.chatapp.common.exception.ApiException;
import jakarta.annotation.PreDestroy;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.IntStream;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
@Component
@EnableConfigurationProperties(AiProperties.class)
public class OpenAiCompatibleProvider implements AiProvider, AutoCloseable {
    private final JsonMapper json;
    private final AiProperties settings;
    private final AiHttpClient http;
    private final AiQuota quota;
    private final Semaphore admission;
    private final Semaphore active;
    // A request must hold an admission permit before registering or waiting on a flight.
    private final ConcurrentHashMap<String, CompletableFuture<JsonNode>> flights = new ConcurrentHashMap<>();
    private final List<Segment> cache;
    private final long ttl;
    private final Circuit circuit = new Circuit();

    public OpenAiCompatibleProvider(AiProperties settings, JsonMapper json) {
        this.settings = settings;
        this.json = json;
        this.http = new AiHttpClient(settings, json);
        this.quota = new AiQuota(settings);
        admission = new Semaphore(settings.maxConcurrentRequests() + settings.maxQueueSize());
        active = new Semaphore(settings.maxConcurrentRequests(), true);
        int entries = settings.cacheMaxEntries();
        int segments = Math.min(entries, 16);
        cache = IntStream.range(0, segments)
                .mapToObj(i -> new Segment(entries / segments + (i < entries % segments ? 1 : 0))).toList();
        ttl = TimeUnit.SECONDS.toNanos(settings.cacheTtlSeconds());
    }

    @Override public boolean configured() { return http.configured(); }
    @Override public boolean enabled(String feature) { return settings.enabled(feature); }

    @Override
    public Result call(long userId, String feature, String scope, String instructions, Object data,
                       boolean refresh, Consumer<JsonNode> validate) {
        return call(userId, feature, scope, instructions, data, refresh, () -> {}, validate);
    }

    @Override
    public Result call(long userId, String feature, String scope, String instructions, Object data,
                       boolean refresh, Runnable beforeSend, Consumer<JsonNode> validate) {
        if (!enabled(feature)) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AI_DISABLED", "Tính năng AI đã tắt.");
        }
        if (!configured()) throw unconfigured();
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("AI requests must run outside a database transaction");
        }
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(settings.requestTimeoutMs());
        if (!admission.tryAcquire()) throw unavailable();
        try {
            String content = json.writeValueAsString(data);
            int estimate = AiHttpClient.estimate(instructions, content);
            if (estimate > settings.maxInputTokens()) {
                throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "AI_BUDGET_EXCEEDED",
                        "Nội dung vượt giới hạn xử lý của AI. Hãy chọn phạm vi nhỏ hơn.");
            }
            byte[] request = http.payload(settings.model(), instructions, content);
            String id = digest(json.writeValueAsBytes(List.of(userId, feature, scope)), request);
            Segment segment = cache.get(Math.floorMod(id.hashCode(), cache.size()));
            var pending = new CompletableFuture<JsonNode>();
            var existing = flights.putIfAbsent(id, pending);
            if (existing != null) return checked(await(existing, deadline), true, validate);
            try {
                JsonNode hit = !refresh && settings.cacheEnabled() ? segment.get(id) : null;
                if (hit != null) {
                    Result result = checked(hit, true, validate);
                    pending.complete(hit);
                    log.debug("ai feature={} cached=true", feature);
                    return result;
                }
                JsonNode output = generate(userId, feature, request, instructions, content, deadline, beforeSend, estimate);
                Result result = checked(output, false, validate);
                // Never persist a response that failed the caller's feature-specific validation.
                if (settings.cacheEnabled() && json.writeValueAsBytes(output).length <= 32768) {
                    segment.put(id, output, ttl);
                }
                pending.complete(output);
                return result;
            } catch (RuntimeException | Error failure) {
                pending.completeExceptionally(failure);
                throw failure;
            } finally {
                flights.remove(id, pending);
            }
        } finally {
            admission.release();
        }
    }

    private static Result checked(JsonNode node, boolean cached, Consumer<JsonNode> validate) {
        JsonNode copy = node.deepCopy();
        try {
            validate.accept(copy);
        } catch (ApiException error) {
            throw error;
        } catch (RuntimeException malformed) {
            throw invalid();
        }
        return new Result(copy, cached);
    }

    private JsonNode generate(long user, String feature, byte[] request, String instructions, String content,
                              long deadline, Runnable beforeSend, int estimate) {
        try {
            if (!active.tryAcquire(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)) throw timeout();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw cancelled();
        }
        try {
            long generation = circuit.check();
            beforeSend.run();
            var reservation = quota.reserve(user, estimate);
            long started = System.nanoTime();
            try {
                JsonNode output = http.generate(request, instructions, content, deadline, beforeSend, actual -> {
                    reservation.settle(actual);
                    log.debug("ai feature={} totalTokens={}", feature, actual);
                });
                circuit.success(generation);
                log.debug("ai feature={} cached=false providerMs={}", feature, elapsed(started));
                return output;
            } catch (ApiException failure) {
                if (failure.getStatus().is5xxServerError() || failure instanceof RateLimited) {
                    circuit.failure(generation, failure);
                }
                log.debug("ai feature={} status={} providerMs={}", feature, failure.getCode(), elapsed(started));
                throw failure;
            }
        } finally {
            active.release();
        }
    }

    private static long elapsed(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    private static JsonNode await(CompletableFuture<JsonNode> pending, long deadline) {
        try {
            return pending.get(deadline - System.nanoTime(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw cancelled();
        } catch (TimeoutException e) {
            throw timeout();
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof ApiException cause) throw cause;
            throw unavailable();
        }
    }

    private static String digest(byte[] scope, byte[] request) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            digest.update(scope);
            return HexFormat.of().formatHex(digest.digest(request));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Scheduled(fixedDelay = 60_000)
    void prune() {
        cache.forEach(Segment::prune);
    }

    // Sharded LRU. The cache never contains original prompts or credentials.
    private static final class Segment {
        private record Entry(JsonNode data, long expiresAt) {}
        private final LinkedHashMap<String, Entry> values = new LinkedHashMap<>(16, 0.75f, true);
        private final int limit;

        Segment(int limit) { this.limit = limit; }

        synchronized JsonNode get(String key) {
            Entry value = values.get(key);
            if (value == null) return null;
            if (value.expiresAt() - System.nanoTime() > 0) return value.data();
            values.remove(key);
            return null;
        }

        synchronized void put(String key, JsonNode data, long ttl) {
            values.put(key, new Entry(data, System.nanoTime() + ttl));
            if (values.size() > limit) values.pollFirstEntry();
        }

        synchronized void prune() {
            long now = System.nanoTime();
            values.values().removeIf(entry -> entry.expiresAt() - now <= 0);
        }
    }

    private static final class Circuit {
        private static final long COOLDOWN = Duration.ofSeconds(30).toNanos();
        private record State(long generation, int failures, long openUntil) {}
        private final AtomicReference<State> state = new AtomicReference<>(new State(0, 0, 0));

        long check() {
            while (true) {
                State current = state.get();
                if (current.failures < 5) return current.generation;
                long now = System.nanoTime();
                if (current.openUntil - now > 0) throw unavailable();
                var probe = new State(current.generation + 1, 5, now + COOLDOWN);
                if (state.compareAndSet(current, probe)) return probe.generation;
            }
        }

        void failure(long generation, ApiException failure) {
            if ("AI_REQUEST_CANCELLED".equals(failure.getCode())) return;
            state.updateAndGet(current -> {
                long now = System.nanoTime();
                if (failure instanceof RateLimited limited) {
                    long delay = TimeUnit.SECONDS.toNanos(limited.retryAfter());
                    if (current.failures >= 5 && current.openUntil - now > delay) return current;
                    return new State(current.generation + 1, 5, now + delay);
                }
                if (current.generation != generation) return current;
                if (current.failures < 4) return new State(generation, current.failures + 1, 0);
                return new State(generation + 1, 5, now + COOLDOWN);
            });
        }

        // A late success must never cancel a newer Retry-After from a parallel request.
        void success(long generation) {
            state.updateAndGet(current -> current.generation == generation && current.failures > 0
                    ? new State(generation, 0, 0) : current);
        }
    }

    @PreDestroy
    @Override public void close() { http.close(); }
}
