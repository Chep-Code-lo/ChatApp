package com.example.chatapp.ai.provider;

import static org.junit.jupiter.api.Assertions.*;

import com.example.chatapp.ai.config.AiProperties;
import com.sun.net.httpserver.HttpServer;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.io.support.ResourcePropertySource;
import org.springframework.mock.env.MockEnvironment;
import tools.jackson.databind.json.JsonMapper;

/** Explicitly run with -Dtest=AiProviderBenchmark. No real credentials or user data. */
class AiProviderBenchmark {
    private static final int ROUNDS = 10;
    private final AtomicInteger live = new AtomicInteger();
    private final AtomicInteger peak = new AtomicInteger();
    private final ConcurrentLinkedQueue<Long> providerDurations = new ConcurrentLinkedQueue<>();
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    void benchmark() throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        byte[] response = json.writeValueAsBytes(Map.of("choices", List.of(Map.of(
                "finish_reason", "stop", "message", Map.of("content", "{\"result\":\"OK\"}"))),
                "usage", Map.of("total_tokens", 9)));
        try (var workers = Executors.newFixedThreadPool(4)) {
            server.setExecutor(workers);
            server.createContext("/v1/chat/completions", exchange -> {
                try (exchange) {
                    long started = System.nanoTime();
                    peak.accumulateAndGet(live.incrementAndGet(), Math::max);
                    try {
                        json.readTree(exchange.getRequestBody());
                        Thread.sleep(20);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    } finally {
                        live.decrementAndGet();
                    }
                    providerDurations.add(System.nanoTime() - started);
                    exchange.sendResponseHeaders(200, response.length);
                    exchange.getResponseBody().write(response);
                }
            });
            server.start();
            MockEnvironment env = new MockEnvironment();
            env.getPropertySources().addLast(new ResourcePropertySource("classpath:application.properties"));
            env.setProperty("AI_BASE_URL", "http://127.0.0.1:" + server.getAddress().getPort());
            env.setProperty("AI_ENABLED", "true");
            env.setProperty("AI_API_KEY", "test-only");
            env.setProperty("AI_MODEL", "mock");
            env.setProperty("AI_RATE_LIMIT_PER_MINUTE", "1000");
            env.setProperty("AI_RATE_LIMIT_PER_DAY", "1000");
            var options = Binder.get(env).bind("app.ai", AiProperties.class).get();
            try (var provider = new OpenAiCompatibleProvider(options, json, new AiQuota(options, new TestUsage(), Long.MAX_VALUE));
                 var clients = Executors.newFixedThreadPool(20)) {
                for (int i = 0; i < 10; i++) execute(provider, "warmup-" + i);
                for (int width : new int[]{1, 5, 10, 20}) {
                    for (String scenario : List.of("cold", "warm", "same")) {
                        peak.set(0);
                        providerDurations.clear();
                        var rows = new ArrayList<Sample>();
                        long begin = System.nanoTime();
                        for (int round = 0; round < ROUNDS; round++) {
                            var ready = new CountDownLatch(width);
                            var start = new CountDownLatch(1);
                            String prefix = width + "-" + round + "-";
                            var batch = java.util.stream.IntStream.range(0, width).mapToObj(id -> clients.submit(() -> {
                                ready.countDown();
                                if (!start.await(5, TimeUnit.SECONDS)) throw new AssertionError("barrier timeout");
                                return execute(provider, prefix + ("same".equals(scenario) ? "one" : id));
                            })).toList();
                            assertTrue(ready.await(5, TimeUnit.SECONDS));
                            start.countDown();
                            for (var task : batch) rows.add(task.get(30, TimeUnit.SECONDS));
                        }
                        long elapsed = System.nanoTime() - begin;
                        var durations = rows.stream().map(Sample::nanos).sorted().toList();
                        long hits = rows.stream().filter(Sample::cached).count();
                        var external = providerDurations.stream().sorted().toList();
                        System.out.printf(Locale.ROOT,
                                "AI-BENCH %s width=%d n=%d p50=%.3f p95=%.3f mock50=%.3f mock95=%.3f "
                                + "rps=%.1f calls=%d reused=%d peak=%d heapMiB=%d threads=%d%n",
                                scenario, width, rows.size(), ms(durations, 50), ms(durations, 95),
                                ms(external, 50), ms(external, 95), rows.size() * 1e9 / elapsed, external.size(),
                                hits, peak.get(), ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() >> 20,
                                ManagementFactory.getThreadMXBean().getThreadCount());
                        int expected = switch (scenario) {
                            case "warm" -> 0;
                            case "same" -> ROUNDS;
                            default -> ROUNDS * width;
                        };
                        assertEquals(expected, external.size());
                        assertEquals(rows.size() - expected, hits);
                        assertTrue(peak.get() <= options.maxConcurrentRequests());
                    }
                }
            } finally {
                server.stop(0);
            }
        }
    }

    private record Sample(long nanos, boolean cached) {}

    private Sample execute(AiProvider provider, String key) {
        long start = System.nanoTime();
        var result = provider.call(42, "WRITING", "test", "Rewrite", Map.of("text", "Test " + key),
                false, body -> assertEquals("OK", body.path("result").asString()));
        return new Sample(System.nanoTime() - start, result.cached());
    }

    private double ms(List<Long> sorted, int percent) {
        return sorted.isEmpty() ? 0 : sorted.get((sorted.size() * percent + 99) / 100 - 1) / 1e6;
    }
}
