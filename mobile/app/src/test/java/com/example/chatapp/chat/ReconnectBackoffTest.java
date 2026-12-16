package com.example.chatapp.chat;

import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class ReconnectBackoffTest {
    @Test
    public void delayGrowsWithinJitterBoundsAndNeverExceedsThirtySeconds() {
        ReconnectBackoff backoff = new ReconnectBackoff();
        for (long base : new long[]{1000, 2000, 4000, 8000, 16000, 30000, 30000}) {
            long delay = backoff.nextMillis();
            assertTrue(delay >= base - base / 5);
            assertTrue(delay <= Math.min(30000, base + base / 5));
        }
    }

    @Test
    public void successfulReconnectResetsDelay() {
        ReconnectBackoff backoff = new ReconnectBackoff();
        backoff.nextMillis();
        backoff.nextMillis();
        backoff.reset();
        long delay = backoff.nextMillis();
        assertTrue(delay >= 800 && delay <= 1200);
    }
}
