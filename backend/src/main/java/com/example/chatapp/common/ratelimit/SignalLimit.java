package com.example.chatapp.common.ratelimit;

import java.util.function.LongSupplier;

/** Per connection, using a monotonic sliding second shared by both socket implementations. */
public final class SignalLimit {
    private final long[] accepted = new long[40];
    private final LongSupplier clock;
    private int next;
    private int count;

    public SignalLimit() { this(System::nanoTime); }

    SignalLimit(LongSupplier clock) { this.clock = clock; }

    public synchronized boolean allow() {
        long now = clock.getAsLong();
        if (count == accepted.length && now - accepted[next] < 1_000_000_000L) return false;
        accepted[next] = now;
        next = (next + 1) % accepted.length;
        count = Math.min(accepted.length, count + 1);
        return true;
    }
}
