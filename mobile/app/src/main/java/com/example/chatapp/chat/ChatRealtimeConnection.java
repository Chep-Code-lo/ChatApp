package com.example.chatapp.chat;

import android.os.Handler;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

final class ChatRealtimeConnection {
    private static final long RECONCILE_MS = 15_000;
    private final Handler main;
    private final ChatData data;
    private final BooleanSupplier authenticated;
    private final Runnable refresh;
    private final Consumer<String> messages;
    private WebSocket socket;
    private boolean running;
    private final ReconnectBackoff backoff = new ReconnectBackoff();

    ChatRealtimeConnection(Handler main, ChatData data, BooleanSupplier authenticated,
                           Runnable refresh, Consumer<String> messages) {
        this.main = main;
        this.data = data;
        this.authenticated = authenticated;
        this.refresh = refresh;
        this.messages = messages;
    }

    void start() {
        if (running || !authenticated.getAsBoolean()) {
            return;
        }
        running = true;
        backoff.reset();
        connect();
        main.postDelayed(reconcile, RECONCILE_MS);
    }

    void stop() {
        running = false;
        main.removeCallbacks(reconnect);
        main.removeCallbacks(reconcile);
        if (socket != null) {
            socket.cancel();
            socket = null;
        }
    }

    boolean send(String payload) {
        return running && authenticated.getAsBoolean() && socket != null && socket.send(payload);
    }

    private final Runnable reconnect = this::connect;
    private final Runnable reconcile = new Runnable() {
        @Override
        public void run() {
            if (running && authenticated.getAsBoolean()) {
                refresh.run();
                main.postDelayed(this, RECONCILE_MS);
            }
        }
    };

    private void connect() {
        if (!running || !authenticated.getAsBoolean() || socket != null) {
            return;
        }
        try {
            socket = data.events(new WebSocketListener() {
                @Override
                public void onOpen(WebSocket connected, Response response) {
                    main.post(() -> {
                        if (socket == connected && authenticated.getAsBoolean()) {
                            backoff.reset();
                            refresh.run();
                        }
                    });
                }

                @Override
                public void onMessage(WebSocket connected, String text) {
                    main.post(() -> {
                        if (socket == connected && authenticated.getAsBoolean()) {
                            messages.accept(text);
                        }
                    });
                }

                @Override
                public void onClosing(WebSocket connected, int code, String reason) {
                    connected.close(1000, null);
                    disconnected(connected);
                }

                @Override
                public void onClosed(WebSocket connected, int code, String reason) {
                    disconnected(connected);
                }

                @Override
                public void onFailure(WebSocket connected, Throwable error, Response response) {
                    disconnected(connected);
                }
            });
        } catch (Exception error) {
            retryConnection();
        }
    }

    private void disconnected(WebSocket disconnected) {
        main.post(() -> {
            if (socket == disconnected) {
                socket = null;
                retryConnection();
            }
        });
    }

    private void retryConnection() {
        if (running && authenticated.getAsBoolean()) {
            main.removeCallbacks(reconnect);
            main.postDelayed(reconnect, backoff.nextMillis());
        }
    }
}
