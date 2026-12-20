package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;
import org.json.JSONObject;
import org.junit.Test;

/** Real request/JSON encoding with a deterministic event queue. No network or credentials. */
public class ChatRealtimeConnectionTest {
    private static final class Queue implements ChatRealtimeConnection.Scheduler {
        final Map<Runnable, Long> delayed = new LinkedHashMap<>();

        @Override public void post(Runnable task, long delay) {
            if (delay == 0) task.run();
            else delayed.put(task, delay);
        }

        @Override public void remove(Runnable task) { delayed.remove(task); }

        void fire(long delay) {
            Runnable task = delayed.entrySet().stream().filter(e -> e.getValue() == delay)
                    .findFirst().orElseThrow().getKey();
            delayed.remove(task);
            task.run();
        }

        void retry() {
            assertEquals(1, delayed.size());
            long wait = delayed.values().iterator().next();
            assertTrue(wait > 0 && wait <= 30_000);
            fire(wait);
        }
    }

    static final class Socket implements WebSocket {
        final Request request;
        final WebSocketListener listener;
        final List<String> sent = new ArrayList<>();
        boolean cancelled;

        Socket(Request request, WebSocketListener listener) {
            this.request = request;
            this.listener = listener;
        }

        @Override public Request request() { return request; }
        @Override public long queueSize() { return 0; }
        @Override public boolean send(String text) { return sent.add(text); }
        @Override public boolean send(ByteString bytes) { throw new AssertionError(); }
        @Override public boolean close(int code, String reason) { return true; }
        @Override public void cancel() { cancelled = true; }

        Response response(int code) {
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(code).message("fixture").build();
        }

        void event(String id, String type, JSONObject data) throws Exception {
            listener.onMessage(this, new JSONObject().put("eventId", id).put("type", type)
                    .put("data", data).toString());
        }

        void ack(long expiry) throws Exception {
            event(UUID.randomUUID().toString(), "auth.refreshed",
                    new JSONObject().put("expiresAt", Instant.ofEpochSecond(expiry).toString()));
        }
    }

    private final UUID login = UUID.randomUUID();
    private final long now = Instant.now().getEpochSecond();
    private String token = jwt(7, login, "access", now + 600);
    private final Queue queue = new Queue();
    private final List<Socket> sockets = new ArrayList<>();
    private final List<String> events = new ArrayList<>();
    private int refreshes, syncs;
    private final ChatData api = new ChatData(URI.create("https://example.invalid/api/v1/"), () -> token,
            request -> { throw new AssertionError("No REST polling"); }, (request, listener) -> {
                Socket socket = new Socket(request, listener);
                sockets.add(socket);
                return socket;
            });
    private final ChatRealtimeConnection channel = new ChatRealtimeConnection(queue, api, 7,
            () -> refreshes++, () -> syncs++, () -> {}, (type, data, eventId) -> events.add(type));

    static String jwt(long account, UUID login, String kind, long expires) {
        String claims = "{\"sub\":\"" + account + "\",\"sessionId\":\"" + login
                + "\",\"kind\":\"" + kind + "\",\"jti\":\"" + UUID.randomUUID() + "\",\"exp\":" + expires + "}";
        return "header." + Base64.getUrlEncoder().withoutPadding()
                .encodeToString(claims.getBytes(StandardCharsets.UTF_8)) + ".fixture";
    }

    private Socket open() {
        channel.start();
        Socket socket = sockets.get(sockets.size() - 1);
        socket.listener.onOpen(socket, socket.response(101));
        return socket;
    }

    @Test public void oneSharedUpgradeAndIdempotentEventsAcrossScreenChangesAndReconnect() throws Exception {
        Socket first = open();
        assertEquals("https://example.invalid/ws", first.request.url().toString());
        assertEquals("Bearer " + token, first.request.header("Authorization"));
        channel.start();
        assertEquals(1, sockets.size());
        assertEquals(2, syncs);
        first.listener.onMessage(first, "invalid");
        first.event("1", "message.created", new JSONObject());
        first.event("1", "message.created", new JSONObject());
        first.event("2", "conversation.updated", new JSONObject());
        first.listener.onFailure(first, new IOException(), null);
        queue.retry();
        Socket second = open();
        assertEquals(3, syncs);
        second.event("1", "message.created", new JSONObject());
        first.event("3", "message.created", new JSONObject());
        first.listener.onClosed(first, 4401, "");
        second.event("4", "conversation.read", new JSONObject());
        assertEquals(List.of("message.created", "conversation.updated", "conversation.read"), events);
        assertEquals(0, refreshes);
        channel.stop();
        assertTrue(second.cancelled && queue.delayed.isEmpty());
        second.listener.onOpen(second, second.response(101));
        second.event("5", "message.created", new JSONObject());
        assertEquals(3, events.size());
        assertEquals(3, syncs);
    }

    @Test public void rotatesInPlaceAndSerializesAcksEvenWhenExpiryIsCapped() throws Exception {
        token = jwt(7, login, "access", now + 55);
        Socket socket = open();
        queue.fire(5000);
        assertEquals(1, refreshes);
        token = jwt(7, login, "access", now + 55);
        channel.tokenChanged();
        JSONObject frame = new JSONObject(socket.sent.get(0));
        assertEquals("auth.refresh", frame.getString("type"));
        assertEquals(1, frame.getJSONObject("data").length());
        assertEquals(token, frame.getJSONObject("data").getString("accessToken"));
        socket.ack(now + 55);
        assertEquals(1, refreshes);
        token = jwt(7, login, "access", now + 600);
        queue.fire(5000);
        token = jwt(7, login, "access", now + 800);
        channel.tokenChanged();
        assertEquals(2, socket.sent.size());
        socket.ack(now + 600);
        assertEquals(3, socket.sent.size());
        socket.ack(now + 800);
        assertFalse(queue.delayed.containsValue(10_000L));
        assertTrue(events.isEmpty());
        assertEquals(1, sockets.size());
        assertEquals(1, syncs);
    }

    @Test public void expiredOrWrongAckAndMissingAckForceFreshHandshake() throws Exception {
        for (long ack : new long[]{now - 10, now + 500, 0}) {
            Socket socket = open();
            token = jwt(7, login, "access", now + 900);
            channel.tokenChanged();
            if (ack == 0) queue.fire(10_000);
            else socket.ack(ack);
            assertTrue(socket.cancelled);
            queue.retry();
            assertEquals("Bearer " + token, sockets.get(sockets.size() - 1).request.header("Authorization"));
        }
        assertEquals(4, sockets.size());
    }

    @Test public void rejectedRefreshNeverRetriesTheRejectedCredential() {
        Socket socket = open();
        token = jwt(7, login, "access", now + 900);
        channel.tokenChanged();
        socket.listener.onClosing(socket, 4401, "");
        socket.listener.onClosed(socket, 4401, "");
        queue.retry();
        queue.retry();
        assertEquals(1, refreshes);
        assertEquals(1, sockets.size());
        token = jwt(7, login, "access", now + 950);
        queue.retry();
        Socket fresh = open();
        assertEquals("Bearer " + token, fresh.request.header("Authorization"));
        assertEquals(2, syncs);
    }

    @Test public void handshake401WaitsForAuthAndLogoutCancelsBackoff() {
        channel.start();
        Socket socket = sockets.get(0);
        socket.listener.onFailure(socket, new IOException(), socket.response(401));
        queue.retry();
        assertEquals(1, sockets.size());
        assertEquals(1, refreshes);
        assertEquals(0, syncs);
        channel.stop();
        assertTrue(queue.delayed.isEmpty());
    }

    @Test public void sessionChangeBlocksBothDirectionsBeforeTheNextTimerTick() throws Exception {
        Socket socket = open();
        token = jwt(7, UUID.randomUUID(), "access", now + 800);
        socket.event("late", "conversation.updated", new JSONObject());
        assertTrue(events.isEmpty());
        assertFalse(channel.send("stale"));
        assertTrue(socket.cancelled && socket.sent.isEmpty());
        assertTrue(queue.delayed.isEmpty());
    }

    @Test public void rotationDuringHandshakeUsesNewTokenOnSameSocketAndIgnoresUnsolicitedAck()
            throws Exception {
        channel.start();
        Socket socket = sockets.get(0);
        token = jwt(7, login, "access", now + 900);
        channel.tokenChanged();
        assertTrue(socket.sent.isEmpty());
        socket.listener.onOpen(socket, socket.response(101));
        assertEquals(1, socket.sent.size());
        socket.ack(now + 900);
        socket.ack(now - 5);
        assertEquals(1, syncs);
        assertFalse(socket.cancelled);
        socket.listener.onClosed(socket, 4401, "");
        assertEquals(1, refreshes);
        queue.retry();
        assertEquals(1, sockets.size());
    }

    @Test public void neverUpgradesWithExpiredTokenOrPushesDifferentLoginOrRefreshToken() {
        token = jwt(7, login, "access", now - 1);
        channel.start();
        assertEquals(1, refreshes);
        assertTrue(sockets.isEmpty());
        channel.stop();
        for (String invalid : new String[]{jwt(8, login, "access", now + 600),
                jwt(7, UUID.randomUUID(), "access", now + 600), jwt(7, login, "refresh", now + 600),
                "not-a-jwt", null}) {
            token = jwt(7, login, "access", now + 800);
            Socket socket = open();
            token = invalid;
            channel.tokenChanged();
            assertTrue(socket.sent.isEmpty());
            assertTrue(socket.cancelled && queue.delayed.isEmpty());
        }
    }
}
