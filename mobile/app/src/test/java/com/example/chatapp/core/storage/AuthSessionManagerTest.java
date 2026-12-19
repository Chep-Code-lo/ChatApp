package com.example.chatapp.core.storage;

import org.junit.Test;
import java.io.IOException;
import java.util.concurrent.*;
import static org.junit.Assert.*;

public class AuthSessionManagerTest {
    private static final class Memory implements AuthSessionManager.Store {
        AuthSessionManager.Pair pair;
        boolean fail;
        Runnable duringWrite;
        public AuthSessionManager.Pair read() { return pair; }
        public void write(AuthSessionManager.Pair value) throws IOException {
            if (fail) throw new IOException();
            pair = value;
            if (duringWrite != null) duringWrite.run();
        }
        public void clear() { pair = null; }
    }

    private final Memory disk = new Memory();
    private final AuthSessionManager manager = new AuthSessionManager(disk);

    private AuthSessionManager.Handle login(long id) throws IOException {
        return manager.login(manager.beginLogin(), id, "a", "r");
    }

    @Test public void restoresBothTokensAndId() throws Exception {
        assertNull(manager.restore());
        login(42);
        AuthSessionManager next = new AuthSessionManager(disk);
        AuthSessionManager.Handle h = next.restore();
        assertEquals(42, h.accountId);
        assertEquals("a", h.get());
        assertEquals("r", next.refreshToken(h));
    }

    @Test public void providerTracksRotationButNotAccountSwitch() throws Exception {
        AuthSessionManager.Handle h = login(1);
        assertTrue(manager.rotate(h, "r", "a2", "r2"));
        assertEquals("a2", h.get());
        assertEquals("r2", manager.refreshToken(h));
        login(2);
        assertNull(h.get());
        assertNull(manager.refreshToken(h));
        assertFalse(manager.clear(h));
        assertFalse(manager.rotate(h, "r2", "old", "old"));
    }

    @Test public void sameUserNewSessionRejectsOldCallback() throws Exception {
        AuthSessionManager.Handle old = login(1);
        AuthSessionManager.Handle fresh = login(1);
        assertNull(old.get());
        assertFalse(manager.rotate(old, "r", "x", "y"));
        assertSame(fresh, manager.currentHandle());
    }

    @Test public void failedWritePreservesOriginalPair() throws Exception {
        AuthSessionManager.Handle h = login(1);
        disk.fail = true;
        assertThrows(IOException.class, () -> manager.rotate(h, "r", "a2", "r2"));
        assertEquals("a", h.get());
        assertEquals("r", manager.refreshToken(h));
        assertEquals("r", disk.pair.refresh);
    }

    @Test public void logoutInvalidatesPendingLoginAndRestore() throws Exception {
        AuthSessionManager.Handle h = login(1);
        long pending = manager.beginLogin();
        assertTrue(manager.clear(h));
        assertNull(manager.login(pending, 2, "x", "y"));
        assertNull(h.get());
        assertNull(new AuthSessionManager(disk).restore());
    }

    @Test public void newerLoginWinsAndEmptyTokenFails() throws Exception {
        long stale = manager.beginLogin();
        login(2);
        assertNull(manager.login(stale, 1, "x", "y"));
        assertThrows(IllegalArgumentException.class,
                () -> manager.login(manager.beginLogin(), 1, "a", " "));
        assertEquals(2, manager.currentHandle().accountId);
    }

    @Test public void cancellationDuringWriteDoesNotReplaceSession() throws Exception {
        AuthSessionManager.Handle original = login(1);
        long ticket = manager.beginLogin();
        disk.duringWrite = () -> manager.cancelLogin(ticket);
        assertNull(manager.login(ticket, 2, "x", "y"));
        assertSame(original, manager.currentHandle());
        assertEquals(1, new AuthSessionManager(disk).restore().accountId);
    }

    @Test public void onlyOneRotationCanCommitForSameRefreshToken() throws Exception {
        AuthSessionManager.Handle h = login(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CyclicBarrier barrier = new CyclicBarrier(2);
            Future<Boolean> a = pool.submit(() -> {
                barrier.await(3, TimeUnit.SECONDS);
                return manager.rotate(h, "r", "one", "one-r");
            });
            Future<Boolean> b = pool.submit(() -> {
                barrier.await(3, TimeUnit.SECONDS);
                return manager.rotate(h, "r", "two", "two-r");
            });
            assertNotEquals(a.get(5, TimeUnit.SECONDS), b.get(5, TimeUnit.SECONDS));
            assertEquals(h.get() + "-r", manager.refreshToken(h));
        } finally {
            pool.shutdownNow();
        }
    }
}
