package com.example.chatapp.core.push;

import static org.junit.Assert.*;

import org.junit.Test;

public class PushHttpFailureTest {
    @Test public void retriesOnlyTemporaryRegistrationFailures() {
        for (int status : new int[]{400, 401, 403, 404, 409}) {
            assertFalse(new PushApi.HttpFailure(status, null).retryable());
        }
        for (int status : new int[]{408, 429, 500, 503}) {
            assertTrue(new PushApi.HttpFailure(status, null).retryable());
        }
    }

    @Test public void respectsRetryAfterAndIgnoresInvalidDelays() {
        assertEquals(60_000L, new PushApi.HttpFailure(429, "60").retryAfterMillis);
        assertEquals(0, new PushApi.HttpFailure(503, "-2").retryAfterMillis);
        assertEquals(0, new PushApi.HttpFailure(503, "invalid").retryAfterMillis);
        assertEquals(0, new PushApi.HttpFailure(503, null).retryAfterMillis);
    }
}
