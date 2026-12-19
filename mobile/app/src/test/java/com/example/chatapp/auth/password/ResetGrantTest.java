package com.example.chatapp.auth.password;

import org.junit.Test;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class ResetGrantTest {
    private static final String ID = "12345678-1234-1234-1234-123456789abc";
    private final ResetGrant grant = new ResetGrant();
    private final OtpChallenge reset = OtpChallenge.issued(ID, "RESET_PASSWORD", 0);

    @Test public void acceptsOnlyRecoveryAndNonBlankToken() {
        assertThrows(IllegalArgumentException.class, () ->
                grant.issue(OtpChallenge.issued(ID, "REGISTER", 0), "test", 0));
        assertThrows(IllegalArgumentException.class, () -> grant.issue(reset, "  ", 0));
        assertNull(grant.take(ID, 0));
    }

    @Test public void expiresAtTenMinutes() {
        grant.issue(reset, "test", 100);
        assertEquals(1, grant.remaining(ID, 600099));
        assertNull(grant.take(ID, 600100));
    }

    @Test public void wrongChallengeCannotConsume() {
        grant.issue(reset, "test", 0);
        assertNull(grant.take("other", 1));
        assertEquals("test", grant.take(ID, 2));
        assertNull(grant.take(ID, 3));
    }

    @Test public void cancellationAndProcessLossRequireVerification() {
        grant.issue(reset, "test", 0);
        assertNull(new ResetGrant().take(ID, 1));
        grant.discard(ID);
        assertNull(grant.take(ID, 2));
    }

    @Test public void onlyOneConcurrentCallerReceivesToken() throws Exception {
        grant.issue(reset, "test", 0);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        CyclicBarrier start = new CyclicBarrier(2);
        try {
            Callable<Boolean> take = () -> {
                start.await(3, TimeUnit.SECONDS);
                return grant.take(ID, 1) != null;
            };
            Future<Boolean> a = pool.submit(take);
            Future<Boolean> b = pool.submit(take);
            assertNotEquals(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }
}
