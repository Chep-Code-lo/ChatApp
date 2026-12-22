package com.example.chatapp.common.ratelimit;

import static org.junit.jupiter.api.Assertions.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class SignalLimitTest {
    @Test
    void windowIsPerConnectionAndSlidesWithoutBoundaryBursts() {
        var time = new AtomicLong();
        var first = new SignalLimit(time::get);
        assertTrue(first.allow());
        time.set(900_000_000L);
        for (int i = 1; i < 40; i++) assertTrue(first.allow());
        assertFalse(first.allow());
        assertTrue(new SignalLimit(time::get).allow());
        time.set(1_000_000_000L);
        assertTrue(first.allow());
        assertFalse(first.allow());
        time.set(1_900_000_000L);
        assertTrue(first.allow());
    }
}
