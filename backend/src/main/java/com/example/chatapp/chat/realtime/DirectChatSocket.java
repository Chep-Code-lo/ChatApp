package com.example.chatapp.chat.realtime;

import com.example.chatapp.chat.service.DirectChatService.Changed;
import com.example.chatapp.chat.dto.DirectCallDto.Signal;
import com.example.chatapp.chat.service.DirectCallService;
import com.example.chatapp.chat.service.DirectCallService.CallChanged;
import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.common.security.AccessTokenVerifier;
import com.example.chatapp.common.security.CurrentUser;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.security.Principal;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.json.JsonMapper;

@Component
public class DirectChatSocket extends TextWebSocketHandler {
    private static final int MAX_CONNECTIONS = 512;
    private static final int MAX_PER_USER = 4;
    private static final long LEASE_MINUTES = 5;

    private record Connection(CurrentUser user, WebSocketSession socket, long openedAt, SignalLimit signals) {}
    private record Invalidation(long conversationId) {}
    private record CallInvalidation(long callId) {}

    private static final class SignalLimit {
        private long window = System.nanoTime();
        private int count;

        synchronized boolean allow() {
            long now = System.nanoTime();
            if (now - window >= TimeUnit.SECONDS.toNanos(1)) {
                window = now;
                count = 0;
            }
            return ++count <= 40;
        }
    }

    private final Map<String, Connection> connections = new HashMap<>();
    private final ThreadPoolExecutor dispatch = new ThreadPoolExecutor(
            2, 4, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(128), new ThreadPoolExecutor.DiscardPolicy());
    private final ScheduledThreadPoolExecutor expiry = new ScheduledThreadPoolExecutor(1);
    private final JsonMapper json;
    private final DirectCallService calls;
    private final JdbcClient jdbc;
    private final ObjectProvider<AccessTokenVerifier> verifiers;

    public DirectChatSocket(JsonMapper json, DirectCallService calls, JdbcClient jdbc,
                            ObjectProvider<AccessTokenVerifier> verifiers) {
        this.json = json;
        this.calls = calls;
        this.jdbc = jdbc;
        this.verifiers = verifiers;
        expiry.scheduleWithFixedDelay(this::expire, 30, 30, TimeUnit.SECONDS);
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws IOException {
        Principal principal = session.getPrincipal();
        if (!(principal instanceof Authentication authentication) || !authentication.isAuthenticated()
                || !(authentication.getPrincipal() instanceof CurrentUser user)) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        session.setTextMessageSizeLimit(64 * 1024);
        if (!active(user, session) || !register(user, session)) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        calls.reconnected(user);
    }

    private synchronized boolean register(CurrentUser user, WebSocketSession session) {
        if (connections.size() >= MAX_CONNECTIONS
                || connections.values().stream().filter(connection -> connection.user().userId().equals(user.userId())).count()
                >= MAX_PER_USER) {
            return false;
        }
        var socket = new ConcurrentWebSocketSessionDecorator(session, 5_000, 32_768);
        connections.put(session.getId(), new Connection(user, socket, System.nanoTime(), new SignalLimit()));
        return true;
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) throws IOException {
        Connection source = snapshot().get(session.getId());
        if (source == null || expired(source) || !source.signals().allow()) {
            session.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        try {
            if (!active(source.user(), source.socket())) {
                session.close(CloseStatus.POLICY_VIOLATION);
                return;
            }
            var relay = calls.relay(source.user(), json.readValue(message.getPayload(), Signal.class));
            broadcast("DIRECT_CALL_SIGNAL", relay.signal(), relay.user(), relay.user(), relay.session());
        } catch (RuntimeException invalid) {
            session.close(CloseStatus.POLICY_VIOLATION);
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        CurrentUser disconnected;
        synchronized (this) {
            Connection removed = connections.remove(session.getId());
            if (removed == null || connections.values().stream().anyMatch(item -> item.user().equals(removed.user()))) {
                return;
            }
            disconnected = removed.user();
        }
        calls.disconnected(disconnected);
    }

    @TransactionalEventListener
    public void onChanged(Changed changed) {
        broadcast("DIRECT_CHAT_CHANGED", new Invalidation(changed.conversationId()), changed.userId(), changed.peerId(), null);
    }

    @TransactionalEventListener
    public void onCallChanged(CallChanged changed) {
        broadcast("DIRECT_CALL_CHANGED", new CallInvalidation(changed.callId()), changed.caller(), changed.callee(), null);
    }

    private void broadcast(String type, Object data, long first, long second, String session) {
        dispatch.execute(() -> notifyParticipants(type, data, first, second, session));
    }

    private void notifyParticipants(String type, Object data, long first, long second, String session) {
        TextMessage message = new TextMessage(json.writeValueAsString(RealtimeEvent.of(type, data)));
        for (Connection connection : snapshot().values()) {
            long user = connection.user().userId();
            if ((user == first || user == second) && (session == null || session.equals(connection.user().sessionId().toString()))) {
                try {
                    if (connection.socket().isOpen()) {
                        if (expired(connection) || !active(connection.user(), connection.socket())) {
                            close(connection);
                        } else {
                            connection.socket().sendMessage(message);
                        }
                    }
                } catch (IOException | RuntimeException exception) {
                    close(connection);
                }
            }
        }
    }

    private synchronized Map<String, Connection> snapshot() {
        return Map.copyOf(connections);
    }

    private void expire() {
        snapshot().values().stream().filter(DirectChatSocket::expired).forEach(this::close);
    }

    private static boolean expired(Connection connection) {
        return System.nanoTime() - connection.openedAt() >= TimeUnit.MINUTES.toNanos(LEASE_MINUTES);
    }

    private void close(Connection connection) {
        try {
            connection.socket().close(CloseStatus.GOING_AWAY);
        } catch (IOException ignored) {
            // A disconnected client recovers missed state over REST.
        } finally {
            afterConnectionClosed(connection.socket(), CloseStatus.GOING_AWAY);
        }
    }

    private boolean active(CurrentUser user, WebSocketSession socket) {
        String authorization = socket.getHandshakeHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        AccessTokenVerifier verifier = verifiers.getIfAvailable();
        if (verifier == null || authorization == null
                || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return false;
        }
        try {
            if (!user.equals(verifier.verify(authorization.substring(7).trim()))) {
                return false;
            }
        } catch (AuthenticationException invalid) {
            return false;
        }
        return jdbc.sql("""
                SELECT COUNT(*) FROM auth_sessions s JOIN users u ON u.id = s.user_id
                WHERE s.id = :session AND s.user_id = :user AND s.revoked_at IS NULL
                    AND s.expires_at > UTC_TIMESTAMP(3) AND u.status = 'ACTIVE'
                """).param("session", user.sessionId().toString()).param("user", user.userId())
                .query(Long.class).single() == 1;
    }

    @PreDestroy
    void shutdown() {
        expiry.shutdownNow();
        dispatch.shutdownNow();
        snapshot().values().forEach(this::close);
    }
}
