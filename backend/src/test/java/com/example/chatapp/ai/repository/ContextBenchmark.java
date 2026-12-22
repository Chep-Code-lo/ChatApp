package com.example.chatapp.ai.repository;

import com.example.chatapp.chat.service.ChatCursor;
import com.zaxxer.hikari.HikariDataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.jdbc.core.namedparam.SqlParameterSource;
import org.springframework.jdbc.core.simple.JdbcClient;

import static org.junit.jupiter.api.Assertions.*;

/** Synthetic data only. No external service, app authentication or provider latency. */
final class ContextBenchmark extends NamedParameterJdbcTemplate {
    private final HikariDataSource pool;
    private final AtomicInteger reads = new AtomicInteger();
    private final AtomicInteger peak = new AtomicInteger();
    private final AiContextRepository repo;
    private volatile boolean explain;

    ContextBenchmark(HikariDataSource pool, ChatCursor cursor) {
        super(pool);
        this.pool = pool;
        repo = new AiContextRepository(JdbcClient.create(this), cursor);
    }

    @Override
    public <T> List<T> query(String sql, SqlParameterSource parameters, RowMapper<T> mapper) {
        reads.incrementAndGet();
        if (explain) {
            var plan = super.query("EXPLAIN ANALYZE " + sql, parameters, (rs, n) -> rs.getString(1));
            System.out.println("AI_EXPLAIN " + plan.getFirst());
        }
        return super.query(sql, parameters, mapper);
    }

    void run(long viewer, long author, long conversation, int count) throws Exception {
        int inserted = getJdbcTemplate().update("""
                INSERT INTO messages(conversation_id,sender_id,client_message_id,original_text)
                WITH RECURSIVE seq(n) AS (SELECT 0 UNION ALL SELECT n+1 FROM seq WHERE n<999)
                SELECT ?,?,UUID(),CONCAT(IF(MOD(a.n+1000*b.n,997)=0,'Deadline đồ án ','Mục số '),a.n+1000*b.n)
                FROM seq a JOIN seq b ON b.n<? WHERE a.n+b.n*1000<? ORDER BY b.n,a.n
                """, conversation, author, (count + 999)/1000, count);
        assertEquals(count, inserted);
        Supplier<AiContextRepository.Window> recent = () -> repo.recent(viewer, conversation, null, 8);
        Supplier<AiContextRepository.Window> summary = () -> repo.summary(viewer, conversation, "LAST_N", null, null, null, 50);
        Supplier<AiContextRepository.Window> rag = () -> repo.search(viewer, conversation, "Deadline đồ án ngày nào?", 10);
        explain = count == 100_000;
        for (var work : List.of(recent, summary, rag)) {
            System.out.printf("AI_WARMUP n=%d selected=%d%n", count, work.get().lines().size());
        }
        explain = false;
        measure(count, "recent", 1, recent);
        measure(count, "summary", 1, summary);
        for (int parallel : count == 100_000 ? new int[]{1,5,10,20} : new int[]{1}) {
            measure(count, "rag", parallel, rag);
        }
    }

    private void measure(int n, String name, int parallel, Supplier<AiContextRepository.Window> work) throws Exception {
        reads.set(0);
        peak.set(0);
        var barrier = new CyclicBarrier(parallel);
        List<Callable<Long>> calls = new ArrayList<>();
        for (int i = 0; i < 40; i++) {
            calls.add(() -> {
                barrier.await(30, TimeUnit.SECONDS);
                long start = System.nanoTime();
                assertFalse(work.get().lines().isEmpty());
                long elapsed = System.nanoTime() - start;
                peak.accumulateAndGet(pool.getHikariPoolMXBean().getActiveConnections(), Math::max);
                return elapsed;
            });
        }
        List<Long> latency = new ArrayList<>();
        try (var executor = new ThreadPoolExecutor(parallel, parallel, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(calls.size()))) {
            for (var future : executor.invokeAll(calls)) latency.add(future.get());
        }
        latency.sort(Long::compareTo);
        var runtime = Runtime.getRuntime();
        System.out.printf(java.util.Locale.ROOT,
                "AI_DB n=%d %s concurrency=%d p50=%.3f p95=%.3f ms reads=%d calls=%d activeSample=%d heapMiB=%d%n",
                n, name, parallel, latency.get(19)/1e6, latency.get(37)/1e6, reads.get(), latency.size(),
                peak.get(), (runtime.totalMemory()-runtime.freeMemory())/1048576);
    }
}
