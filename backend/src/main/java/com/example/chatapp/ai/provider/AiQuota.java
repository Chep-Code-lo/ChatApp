package com.example.chatapp.ai.provider;

import com.example.chatapp.ai.config.AiProperties;
import com.example.chatapp.common.exception.ApiException;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.IntStream;
import org.springframework.http.HttpStatus;

/** Fixed UTC windows per caller. A full stripe fails closed instead of dropping active counters. */
final class AiQuota {
    private static final int STRIPES = 32;
    private final Stripe[] counters = IntStream.range(0, STRIPES).mapToObj(i -> new Stripe()).toArray(Stripe[]::new);
    private final AiProperties settings;

    AiQuota(AiProperties settings) {
        this.settings = settings;
    }

    private static final class Stripe {
        final Map<Long, Usage> accounts = new HashMap<>();
        long day = -1;
    }

    private static final class Usage {
        long minute;
        int perMinute;
        int perDay;
        long reserved;
    }

    /** Reserve the maximum for the entire logical generation, including in-flight requests. */
    Reservation reserve(long user, int inputBytes) {
        long now = Instant.now().getEpochSecond();
        long day = now / 86_400;
        Stripe stripe = counters[Long.hashCode(user) & (STRIPES - 1)];
        synchronized (stripe) {
            if (stripe.day < day) {
                stripe.accounts.clear();
                stripe.day = day;
            }
            if (stripe.accounts.size() >= 2048 && !stripe.accounts.containsKey(user)) {
                throw new AiProvider.RateLimited(60);
            }
            Usage usage = stripe.accounts.computeIfAbsent(user, ignored -> new Usage());
            if (usage.minute < now / 60) {
                usage.minute = now / 60;
                usage.perMinute = 0;
            }
            if (usage.perDay >= settings.rateLimitPerDay()) throw new AiProvider.RateLimited(86_400 - now % 86_400);
            if (usage.perMinute >= settings.rateLimitPerMinute()) throw new AiProvider.RateLimited(60 - now % 60);
            int charge = inputBytes + settings.maxOutputTokens();
            if (usage.reserved + charge > settings.dailyTokenBudget()) {
                throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "AI_BUDGET_EXCEEDED",
                        "Đã dùng hết hạn mức token AI trong ngày.");
            }
            usage.perMinute++;
            usage.perDay++;
            usage.reserved += charge;
            return actual -> {
                // Providers without usage reporting leave the conservative estimate in place.
                if (actual > 0) {
                    synchronized (stripe) {
                        usage.reserved += (long) actual - charge;
                    }
                }
            };
        }
    }

    interface Reservation {
        void settle(int actual);
    }
}
