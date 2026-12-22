package com.example.chatapp.ai.provider;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.function.UnaryOperator;

final class TestUsage implements AiQuota.Store {
    private record Key(LocalDate day, long user) {}
    private static final AiQuota.Usage ZERO = new AiQuota.Usage(0, 0, 0, 0);
    private final Map<Key, AiQuota.Usage> rows = new HashMap<>();

    synchronized AiQuota.Usage usage(long user) {
        return rows.entrySet().stream().filter(entry -> entry.getKey().user() == user)
                .map(Map.Entry::getValue).findFirst().orElseThrow();
    }

    public synchronized void update(LocalDate day, long user, UnaryOperator<AiQuota.Usage> global,
                                    UnaryOperator<AiQuota.Usage> account) {
        var all = new Key(day, 0);
        var one = new Key(day, user);
        var total = global.apply(rows.getOrDefault(all, ZERO));
        var personal = account.apply(rows.getOrDefault(one, ZERO));
        rows.put(all, total);
        rows.put(one, personal);
    }
}
