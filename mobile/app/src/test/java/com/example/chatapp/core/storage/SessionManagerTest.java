package com.example.chatapp.core.storage;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.Test;

public class SessionManagerTest {
    private final SessionManager sessions = new SessionManager();

    @Test
    public void rejectsMissingOrInvalidCredentials() {
        assertNull(sessions.current());
        assertThrows(IllegalArgumentException.class, () -> sessions.bind(0, () -> "unused"));
        assertThrows(IllegalArgumentException.class, () -> sessions.bind(1, null));
        for (String value : new String[]{null, "", " ", "abc\r\nxyz", "abc def"}) {
            assertThrows(IllegalArgumentException.class, () -> sessions.bind(1, () -> value));
        }
        assertNull(sessions.current());
    }

    @Test
    public void refreshReadsTheLatestTokenWithoutRecreatingTheSession() {
        AtomicReference<String> token = new AtomicReference<>("first");
        Supplier<String> source = token::get;
        SessionManager.Session session = sessions.bind(73, source);
        assertEquals(73, session.accountId);
        token.set("refreshed");
        assertSame(session, sessions.bind(73, source));
        assertEquals("refreshed", session.get());
        token.set(null);
        assertNull(session.get());
    }

    @Test
    public void oldLogoutCannotClearNewLoginForTheSameAccount() {
        SessionManager.Session first = sessions.bind(7, () -> "first");
        SessionManager.Session second = sessions.bind(7, () -> "second");
        assertNull(first.get());
        assertFalse(sessions.clear(first));
        assertSame(second, sessions.current());
        assertEquals("second", second.get());
        assertTrue(sessions.clear(second));
        assertNull(second.get());
        assertNull(sessions.current());
        assertFalse(sessions.clear(second));
    }

    @Test
    public void switchingAccountsDuringReadDropsTheLateResult() {
        AtomicReference<Runnable> duringRead = new AtomicReference<>(() -> {});
        SessionManager.Session old = sessions.bind(11, () -> {
            duringRead.get().run();
            return "old";
        });
        duringRead.set(() -> sessions.bind(12, () -> "new"));
        assertNull(old.get());
        assertEquals(12, sessions.current().accountId);
        assertEquals("new", sessions.current().get());
    }
}
