package com.example.chatapp.auth;

import com.example.chatapp.core.storage.AuthSessionManager;
import com.example.chatapp.core.storage.AuthTestSessions;
import java.io.IOException;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.Test;
import static org.junit.Assert.*;

public class SessionRenewalTest {
    private final AuthSessionManager manager = AuthTestSessions.memory();
    private final AtomicInteger calls = new AtomicInteger();
    private final AtomicInteger changed = new AtomicInteger();
    private final AtomicInteger ended = new AtomicInteger();

    private OkHttpClient client(boolean offline) {
        return new OkHttpClient.Builder().addInterceptor(chain -> {
            calls.incrementAndGet();
            assertEquals("https://api.hackerlo.online/api/v1/auth/refresh", chain.request().url().toString());
            assertNull(chain.request().header("Authorization"));
            assertTrue(chain.request().body().isOneShot());
            Buffer buffer = new Buffer();
            chain.request().body().writeTo(buffer);
            assertEquals("{\"refreshToken\":\"old-r\"}", buffer.readUtf8());
            if (offline) throw new IOException("Lost response");
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body(ResponseBody.create(
                            "{\"accessToken\":\"new-a\",\"refreshToken\":\"new-r\"}", null)).build();
        }).build();
    }

    @Test public void simultaneousExpiryRotatesOnce() throws Exception {
        AuthSessionManager.Handle owner = manager.login(manager.beginLogin(), 12, "old-a", "old-r");
        OkHttpClient http = client(false);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        CyclicBarrier start = new CyclicBarrier(4);
        try {
            java.util.List<Future<Boolean>> results = new java.util.ArrayList<>();
            for (int i = 0; i < 4; i++) results.add(pool.submit(() -> {
                start.await(5, TimeUnit.SECONDS);
                return SessionRenewal.renew(manager, owner, "old-a", http,
                        changed::incrementAndGet, ended::incrementAndGet);
            }));
            for (Future<Boolean> result : results) assertTrue(result.get(8, TimeUnit.SECONDS));
        } finally { pool.shutdownNow(); }
        assertEquals(1, calls.get());
        assertEquals(1, changed.get());
        assertEquals(0, ended.get());
        assertEquals("new-a", owner.get());
        assertEquals("new-r", manager.refreshToken(owner));
    }

    @Test public void lostResponseNeverReplaysOrClearsAnotherLogin() throws Exception {
        AuthSessionManager.Handle owner = manager.login(manager.beginLogin(), 12, "old-a", "old-r");
        OkHttpClient http = client(true);
        assertFalse(SessionRenewal.renew(manager, owner, "old-a", http,
                changed::incrementAndGet, ended::incrementAndGet));
        assertNull(manager.currentHandle());
        AuthSessionManager.Handle other = manager.login(manager.beginLogin(), 15, "other", "other-r");
        assertFalse(SessionRenewal.renew(manager, owner, "old-a", http,
                changed::incrementAndGet, ended::incrementAndGet));
        assertSame(other, manager.currentHandle());
        assertEquals(1, calls.get());
        assertEquals(1, ended.get());
        assertEquals(0, changed.get());
    }
}
