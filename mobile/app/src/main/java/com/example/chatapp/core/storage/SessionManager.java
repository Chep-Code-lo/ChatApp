package com.example.chatapp.core.storage;

import java.util.function.Supplier;

/** In-memory handoff from Auth. Only Auth stores credentials and refreshes them. */
public final class SessionManager {
    private Session current;

    public Session current() {
        return current;
    }

    /** Bind on the main thread after Auth has verified the account and established its session. */
    public Session bind(long accountId, Supplier<String> source) {
        if (accountId <= 0 || source == null || !usable(source.get())) {
            throw new IllegalArgumentException("A signed-in account and an access token are required");
        }
        if (current != null && current.accountId == accountId && current.source == source) {
            return current;
        }
        if (current != null) current.source = null;
        current = new Session(accountId, source);
        return current;
    }

    /** A late logout from an old session must not sign out a newer one, even for the same user. */
    public boolean clear(Session expected) {
        if (expected == null || current != expected) return false;
        current.source = null;
        current = null;
        return true;
    }

    private static boolean usable(String token) {
        if (token == null || token.isEmpty()) return false;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c <= ' ' || c > '~') return false;
        }
        return true;
    }

    public static final class Session implements Supplier<String> {
        public final long accountId;
        private volatile Supplier<String> source;

        private Session(long accountId, Supplier<String> source) {
            this.accountId = accountId;
            this.source = source;
        }

        @Override
        public String get() {
            Supplier<String> bound = source;
            if (bound == null) return null;
            String token = bound.get();
            return usable(token) && source == bound ? token : null;
        }
    }
}
