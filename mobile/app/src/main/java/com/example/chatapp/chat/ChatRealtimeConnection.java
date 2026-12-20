package com.example.chatapp.chat;

import java.io.IOException;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashSet;
import java.util.UUID;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import org.json.JSONException;
import org.json.JSONObject;

/** One connection per login. All transitions, including OkHttp callbacks, run on the main queue. */
final class ChatRealtimeConnection {
    interface EventSink {
        void accept(String type, JSONObject payload, String eventId);
    }

    interface Scheduler {
        void post(Runnable task, long delayMillis);
        void remove(Runnable task);
    }

    private static final long CHECK_TOKEN_MS = 5_000;
    private static final long ACK_TIMEOUT_MS = 10_000;
    private final Scheduler main;
    private final ChatData data;
    private final long user;
    private final Runnable requestRefresh;
    private final Runnable connected;
    private final Runnable disconnected;
    private final EventSink events;
    private final ReconnectBackoff backoff = new ReconnectBackoff();
    private final LinkedHashSet<String> received = new LinkedHashSet<>();
    private final Runnable reconnect = this::connect;
    private final Runnable checkToken = this::tokenChanged;
    private final Runnable ackTimeout = () -> disconnect(false);
    private WebSocket socket;
    private boolean running, open;
    private UUID sessionId, rejected, requested;
    private Instant requestedExpiry;
    private ChatSocketAccess active, pending;

    ChatRealtimeConnection(Scheduler main, ChatData data, long user, Runnable requestRefresh,
                           Runnable connected, Runnable disconnected, EventSink events) {
        this.main = main;
        this.data = data;
        this.user = user;
        this.requestRefresh = requestRefresh;
        this.connected = connected;
        this.disconnected = disconnected;
        this.events = events;
    }

    void start() {
        if (running) {
            // A different screen may become visible before the previous one's onStop.
            if (open) {
                tokenChanged();
                if (open) connected.run();
            }
            return;
        }
        running = true;
        connect();
    }

    void stop() {
        running = false;
        main.remove(reconnect);
        clearSocket();
    }

    boolean send(String payload) {
        return open && payload != null && access(data.accessToken()) != null && socket.send(payload);
    }

    private ChatSocketAccess access(String token) {
        ChatSocketAccess next = ChatSocketAccess.read(token, user);
        if (next == null || (sessionId != null && !sessionId.equals(next.session))) {
            stop();
            return null;
        }
        sessionId = next.session;
        return next;
    }

    private void connect() {
        if (!running || socket != null) return;
        String token = data.accessToken();
        ChatSocketAccess next = access(token);
        if (next == null) return;
        if (next.id.equals(rejected) || !next.expires.isAfter(Instant.now())) {
            retry();
            renew(next);
            return;
        }
        active = next;
        try {
            socket = data.events(token, listener);
        } catch (IOException | IllegalArgumentException error) {
            disconnect(false);
        }
    }

    // Auth owns refresh, storage and revocation. Never retain the raw access token here.
    private void renew(ChatSocketAccess current) {
        if (current.id.equals(requested)) return;
        requested = current.id;
        requestedExpiry = current.expires;
        requestRefresh.run();
    }

    void tokenChanged() {
        if (!open) return; // Handshake and backoff both re-read the login's in-memory supplier.
        main.remove(checkToken);
        String token = data.accessToken();
        ChatSocketAccess next = access(token);
        if (next == null) return;
        Instant now = Instant.now();
        if (!active.expires.isAfter(now) || !next.expires.isAfter(now)) {
            disconnect(false);
            if (!next.expires.isAfter(now)) renew(next);
            return;
        }
        // Fallback for a plain Supplier that rotates without notifying Chat. No HTTP polling.
        main.post(checkToken, CHECK_TOKEN_MS);
        if (pending != null) return;
        if (!next.id.equals(active.id)) {
            try {
                JSONObject frame = new JSONObject().put("type", "auth.refresh")
                        .put("data", new JSONObject().put("accessToken", token));
                if (!socket.send(frame.toString())) {
                    disconnect(false);
                    return;
                }
                pending = next;
                main.post(ackTimeout, ACK_TIMEOUT_MS);
            } catch (JSONException invalid) {
                disconnect(false);
            }
        } else if (!active.expires.isAfter(now.plusSeconds(60)) && !active.expires.equals(requestedExpiry)) {
            // Session expiry may cap consecutive access tokens at the same instant.
            renew(active);
        }
    }

    private void acknowledge(JSONObject payload) {
        if (pending == null) return;
        try {
            Instant expires = Instant.parse(payload.optString("expiresAt"));
            if (expires.equals(pending.expires) && expires.isAfter(Instant.now())) {
                active = pending;
                pending = null;
                main.remove(ackTimeout);
                tokenChanged(); // A second rotation may have happened while waiting.
                return;
            }
        } catch (DateTimeParseException ignored) {
            // Re-establish with the current session instead of trusting an invalid acknowledgement.
        }
        disconnect(false);
    }

    private void receive(String text) {
        if (!open || access(data.accessToken()) == null) return;
        try {
            JSONObject envelope = new JSONObject(text);
            String type = envelope.getString("type");
            JSONObject payload = envelope.getJSONObject("data");
            Object id = envelope.opt("eventId");
            if (!(id instanceof String) || ((String) id).isBlank() || !received.add((String) id)) return;
            if (received.size() > 256) received.remove(received.iterator().next());
            if ("auth.refreshed".equals(type)) acknowledge(payload);
            else events.accept(type, payload, (String) id);
        } catch (JSONException ignored) {
            // Ignore malformed frames. Only REST advances history and unread snapshots.
        }
    }

    private final WebSocketListener listener = new WebSocketListener() {
        @Override public void onOpen(WebSocket source, Response response) {
            main.post(() -> {
                if (socket != source || open) return;
                open = true;
                tokenChanged();
                if (open) {
                    backoff.reset();
                    connected.run();
                }
            }, 0);
        }

        @Override public void onMessage(WebSocket source, String text) {
            main.post(() -> {
                if (socket == source) receive(text);
            }, 0);
        }

        @Override public void onClosing(WebSocket source, int code, String reason) {
            source.close(1000, null);
            closed(source, code);
        }

        @Override public void onClosed(WebSocket source, int code, String reason) {
            closed(source, code);
        }

        @Override public void onFailure(WebSocket source, Throwable error, Response response) {
            closed(source, response == null ? 0 : response.code());
        }

        private void closed(WebSocket source, int code) {
            main.post(() -> {
                if (source == socket) disconnect(code == 4401 || code == 401);
            }, 0);
        }
    };

    private void clearSocket() {
        main.remove(checkToken);
        main.remove(ackTimeout);
        open = false;
        active = pending = null;
        WebSocket previous = socket;
        socket = null;
        if (previous != null) previous.cancel();
    }

    private void disconnect(boolean unauthorized) {
        ChatSocketAccess last = pending != null ? pending : active;
        clearSocket();
        if (!running) return;
        disconnected.run();
        retry();
        if (unauthorized && last != null) {
            rejected = last.id;
            ChatSocketAccess current = access(data.accessToken());
            if (current != null && current.id.equals(rejected)) renew(current);
        }
    }

    private void retry() {
        main.remove(reconnect);
        main.post(reconnect, backoff.nextMillis());
    }
}
