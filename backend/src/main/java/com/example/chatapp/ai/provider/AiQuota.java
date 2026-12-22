package com.example.chatapp.ai.provider;

import com.example.chatapp.ai.config.AiProperties;
import com.example.chatapp.common.exception.ApiException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.function.UnaryOperator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
final class AiQuota {
    record Usage(int requests, int minute, int minuteRequests, long tokens) {
        Usage adjust(long delta) { return new Usage(requests, minute, minuteRequests, tokens + delta); }
    }

    interface Store {
        void update(LocalDate day, long user, UnaryOperator<Usage> global, UnaryOperator<Usage> account);
    }

    interface Reservation {
        void settle(int actual);
        default void rejected() { settle(0); }
    }

    private final AiProperties settings;
    private final Store store;
    private final long globalBudget;

    AiQuota(AiProperties settings, Store store, @Value("${app.ai.global-daily-token-budget:3000000}") long globalBudget) {
        if (globalBudget <= 0) throw new IllegalArgumentException("Global AI budget must be positive");
        this.settings = settings;
        this.store = store;
        this.globalBudget = globalBudget;
    }

    Reservation reserve(long user, int inputBytes) {
        if (user <= 0) throw new IllegalArgumentException("Invalid AI account");
        Instant now = Instant.now();
        LocalDate day = LocalDate.ofInstant(now, ZoneOffset.UTC);
        long seconds = now.getEpochSecond();
        int minute = (int) (seconds % 86_400 / 60);
        long charge = (long) inputBytes + settings.maxOutputTokens();
        store.update(day, user, total -> {
            requireBudget(total, charge, globalBudget);
            return total.adjust(charge);
        }, account -> {
            int recent = account.minute() == minute ? account.minuteRequests() : 0;
            if (account.requests() >= settings.rateLimitPerDay()) throw new AiProvider.RateLimited(86_400 - seconds % 86_400);
            if (recent >= settings.rateLimitPerMinute()) throw new AiProvider.RateLimited(60 - seconds % 60);
            requireBudget(account, charge, settings.dailyTokenBudget());
            return new Usage(account.requests() + 1, minute, recent + 1, account.tokens() + charge);
        });
        // A timeout or a missing usage field keeps the conservative reservation.
        var settled = new java.util.concurrent.atomic.AtomicBoolean();
        return actual -> {
            if (actual < 0 || !settled.compareAndSet(false, true) || actual == charge) return;
            UnaryOperator<Usage> adjust = usage -> usage.adjust(actual - charge);
            store.update(day, user, adjust, adjust);
        };
    }

    private static void requireBudget(Usage usage, long charge, long limit) {
        if (charge > limit - usage.tokens())
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "AI_BUDGET_EXCEEDED",
                    "Đã dùng hết hạn mức token AI trong ngày.");
    }
}
