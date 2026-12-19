package com.example.chatapp.common.ratelimit;

import com.example.chatapp.common.exception.ApiException;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class MessageRateLimit {
    private static final int QUOTA = 60;
    private static final long WINDOW = TimeUnit.MINUTES.toNanos(1);
    private final Map<Long, ArrayDeque<Long>> requests = new HashMap<>();

    public static final class Exceeded extends ApiException {
        private final long retryAfter;

        private Exceeded(long retryAfter) {
            super(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Vui lòng thử lại sau.");
            this.retryAfter = retryAfter;
        }

        public long retryAfter() {
            return retryAfter;
        }
    }

    public synchronized void acquire(long userId, int cost) {
        acquire(userId, cost, System.nanoTime());
    }

    // All destinations must fit in the same window. Rejections consume no quota.
    synchronized void acquire(long userId, int cost, long now) {
        if (cost < 1 || cost > QUOTA) throw new IllegalArgumentException("Invalid message cost");
        var times = requests.computeIfAbsent(userId, ignored -> new ArrayDeque<>());
        while (!times.isEmpty() && now - times.getFirst() >= WINDOW) times.removeFirst();
        int excess = times.size() + cost - QUOTA;
        if (excess > 0) {
            var oldest = times.iterator();
            for (int i = 1; i < excess; i++) oldest.next();
            throw new Exceeded(60 - TimeUnit.NANOSECONDS.toSeconds(now - oldest.next()));
        }
        for (int i = 0; i < cost; i++) times.addLast(now);
    }

    @Scheduled(fixedDelay = 60_000)
    synchronized void prune() {
        long now = System.nanoTime();
        requests.values().removeIf(times -> now - times.getLast() >= WINDOW);
    }
}
