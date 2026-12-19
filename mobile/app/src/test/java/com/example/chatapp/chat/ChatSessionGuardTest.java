package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;

public class ChatSessionGuardTest {
    @Test
    public void queuedWorkIsSkippedAfterLogout() {
        AtomicBoolean active = new AtomicBoolean(true);
        ChatSessionGuard guard = new ChatSessionGuard(active::get, () -> "token");
        Runnable pending = guard.ifActive(() -> fail("Stale operation executed"));
        active.set(false);
        pending.run();
    }

    @Test
    public void oldSessionDoesNotReadNewAccountToken() {
        ChatSessionGuard guard = new ChatSessionGuard(() -> false, () -> {
            fail("Token supplier called after logout");
            return "other-account";
        });
        assertNull(guard.get());
    }

    @Test
    public void accountSwitchDuringTokenLookupDiscardsResult() {
        AtomicBoolean active = new AtomicBoolean(true);
        ChatSessionGuard guard = new ChatSessionGuard(active::get, () -> {
            active.set(false);
            return "other-account";
        });
        assertNull(guard.get());
    }

    @Test
    public void activeSessionRunsOnceAndUsesRefreshedToken() {
        AtomicReference<String> token = new AtomicReference<>("first");
        ChatSessionGuard guard = new ChatSessionGuard(() -> true, token::get);
        AtomicInteger count = new AtomicInteger();
        guard.ifActive(count::incrementAndGet).run();
        assertEquals(1, count.get());
        assertEquals("first", guard.get());
        token.set("refreshed");
        assertEquals("refreshed", guard.get());
    }
}
