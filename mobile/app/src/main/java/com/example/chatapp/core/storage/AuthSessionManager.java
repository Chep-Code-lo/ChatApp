package com.example.chatapp.core.storage;

import java.io.IOException;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;

/** One process-wide session. Mutating methods and restore perform I/O on a worker. */
public final class AuthSessionManager {
    interface Store {
        Pair read() throws IOException;
        void write(Pair pair) throws IOException;
        void clear() throws IOException;
    }

    static final class Pair {
        final long accountId;
        final String access, refresh;

        Pair(long accountId, String access, String refresh) {
            if (accountId <= 0 || access == null || access.isBlank()
                    || refresh == null || refresh.isBlank()) {
                throw new IllegalArgumentException("Incomplete session");
            }
            this.accountId = accountId;
            this.access = access;
            this.refresh = refresh;
        }
    }

    public final class Handle implements Supplier<String> {
        public final long accountId;
        private Handle(long id) { accountId = id; }

        @Override public String get() {
            Snapshot snapshot = current;
            return snapshot != null && snapshot.handle == this ? snapshot.pair.access : null;
        }
    }

    private static final class Snapshot {
        final Handle handle;
        final Pair pair;
        Snapshot(Handle handle, Pair pair) {
            this.handle = handle;
            this.pair = pair;
        }
    }

    private final Store store;
    private final AtomicLong attempts = new AtomicLong();
    private volatile Snapshot current;
    private boolean initialized;

    AuthSessionManager(Store store) { this.store = store; }

    public long beginLogin() { return attempts.incrementAndGet(); }

    public void cancelLogin(long attempt) {
        attempts.compareAndSet(attempt, attempt + 1);
    }

    public Handle currentHandle() {
        Snapshot snapshot = current;
        return snapshot == null ? null : snapshot.handle;
    }

    /** Returns a local candidate only. The backend must still authorize the session. */
    public synchronized Handle restore() throws IOException {
        if (!initialized) {
            Pair pair = store.read();
            if (pair != null) current = new Snapshot(new Handle(pair.accountId), pair);
            initialized = true;
        }
        return currentHandle();
    }

    public synchronized Handle login(long attempt, long id, String access, String refresh)
            throws IOException {
        Pair pair = new Pair(id, access, refresh);
        if (attempt <= 0 || attempts.get() != attempt) return null;
        store.write(pair);
        if (!attempts.compareAndSet(attempt, attempt + 1)) {
            if (current == null) store.clear();
            else store.write(current.pair);
            return null;
        }
        initialized = true;
        Handle handle = new Handle(id);
        current = new Snapshot(handle, pair);
        return handle;
    }

    public String refreshToken(Handle handle) {
        Snapshot snapshot = current;
        return snapshot != null && snapshot.handle == handle ? snapshot.pair.refresh : null;
    }

    public synchronized boolean rotate(Handle handle, String expectedRefresh,
                                       String access, String refresh) throws IOException {
        Snapshot snapshot = current;
        if (snapshot == null || snapshot.handle != handle
                || !snapshot.pair.refresh.equals(expectedRefresh)) return false;
        Pair pair = new Pair(handle.accountId, access, refresh);
        store.write(pair);
        current = new Snapshot(handle, pair);
        return true;
    }

    public synchronized boolean clear(Handle expected) throws IOException {
        if (expected != null && expected != currentHandle()) return false;
        attempts.incrementAndGet();
        current = null;
        initialized = true;
        store.clear();
        return true;
    }
}
