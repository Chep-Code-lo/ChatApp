package com.example.chatapp.common.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class MessageRateLimitTest {
    @Test
    void forwardWaitsForAllSlotsAndDoesNotPartiallyConsumeQuota() {
        var limit = new MessageRateLimit();
        limit.acquire(7, 1, 0);
        limit.acquire(7, 58, TimeUnit.SECONDS.toNanos(5));
        var rejected = assertThrows(MessageRateLimit.Exceeded.class,
                () -> limit.acquire(7, 3, TimeUnit.SECONDS.toNanos(10)));
        assertThat(rejected.retryAfter()).isEqualTo(55);
        limit.acquire(7, 1, TimeUnit.SECONDS.toNanos(11));
        limit.acquire(8, 5, TimeUnit.SECONDS.toNanos(11));
        limit.acquire(7, 1, TimeUnit.SECONDS.toNanos(60));
    }

    @Test
    void concurrentForwardsCannotOverspend() {
        var limit = new MessageRateLimit();
        var successes = new AtomicInteger();
        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 100; i++) threads.submit(() -> {
                try {
                    limit.acquire(11, 5);
                    successes.incrementAndGet();
                } catch (MessageRateLimit.Exceeded expected) {
                    // The remaining batches cannot fit.
                }
            });
        }
        assertThat(successes.get()).isEqualTo(12);
    }
}
