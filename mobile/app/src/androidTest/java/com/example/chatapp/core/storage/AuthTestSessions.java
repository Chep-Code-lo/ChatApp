package com.example.chatapp.core.storage;

public final class AuthTestSessions {
    private AuthTestSessions() {}

    public static AuthSessionManager memory() {
        return new AuthSessionManager(new AuthSessionManager.Store() {
            private AuthSessionManager.Pair saved;
            @Override public AuthSessionManager.Pair read() { return saved; }
            @Override public void write(AuthSessionManager.Pair pair) { saved = pair; }
            @Override public void clear() { saved = null; }
        });
    }
}
