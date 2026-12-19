package com.example.chatapp.chat;

import java.util.concurrent.ThreadLocalRandom;

final class ReconnectBackoff {
    private static final long MAX_MS = 30_000;
    private long delay = 1_000;

    long nextMillis() {
        long lower = delay - delay / 5;
        long upper = Math.min(MAX_MS, delay + delay / 5);
        delay = Math.min(MAX_MS, delay * 2);
        return ThreadLocalRandom.current().nextLong(lower, upper + 1);
    }

    void reset() {
        delay = 1_000;
    }
}
