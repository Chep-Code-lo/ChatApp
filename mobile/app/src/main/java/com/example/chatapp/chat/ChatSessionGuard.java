package com.example.chatapp.chat;

import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

final class ChatSessionGuard implements Supplier<String> {
    private final BooleanSupplier active;
    private final Supplier<String> accessToken;

    ChatSessionGuard(BooleanSupplier active, Supplier<String> accessToken) {
        this.active = active;
        this.accessToken = accessToken;
    }

    @Override
    public String get() {
        if (!active.getAsBoolean()) {
            return null;
        }
        String token = accessToken.get();
        // Logout or account switching can happen while the supplier refreshes the token.
        return active.getAsBoolean() ? token : null;
    }

    Runnable ifActive(Runnable task) {
        return () -> {
            if (active.getAsBoolean()) {
                task.run();
            }
        };
    }
}
