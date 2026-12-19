package com.example.chatapp.group;

import com.example.chatapp.common.exception.ApiException;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/** Per-account sliding windows for the single backend instance in v2.3. */
@Component
class GroupRateLimit {
    enum Action {
        SEARCH(30, 60), REQUEST(30, 3600), JOIN(20, 3600);

        final int maximum;
        final long windowMs;

        Action(int maximum, int seconds) {
            this.maximum = maximum;
            this.windowMs = seconds * 1000L;
        }
    }

    static final class Exceeded extends ApiException {
        final long retryAfter;

        Exceeded(long retryAfter) {
            super(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Vui lòng thử lại sau.");
            this.retryAfter = retryAfter;
        }
    }

    private record Key(long userId, Action action) { }
    private final Map<Key, ArrayDeque<Long>> windows = new HashMap<>();
    private final Clock clock;
    private long nextCleanup;

    GroupRateLimit() { this(Clock.systemUTC()); }
    GroupRateLimit(Clock clock) { this.clock = clock; }

    synchronized void check(long userId, Action action) {
        long now = clock.millis();
        if (now >= nextCleanup) {
            windows.values().removeIf(times -> times.isEmpty() || times.getLast() <= now);
            nextCleanup = now + 60_000;
        }
        var times = windows.computeIfAbsent(new Key(userId, action), ignored -> new ArrayDeque<>());
        while (!times.isEmpty() && times.getFirst() <= now) times.removeFirst();
        if (times.size() >= action.maximum) throw new Exceeded(Math.ceilDiv(times.getFirst() - now, 1000L));
        times.addLast(now + action.windowMs);
    }
}
