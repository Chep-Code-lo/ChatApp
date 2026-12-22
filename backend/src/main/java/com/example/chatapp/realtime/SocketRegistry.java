package com.example.chatapp.realtime;

import com.example.chatapp.common.ratelimit.SignalLimit;
import com.example.chatapp.auth.service.SessionService;
import com.example.chatapp.chat.service.MessageSendService;
import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.group.dto.GroupEventDtos;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.socket.*;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
@Slf4j
public class SocketRegistry implements RealtimePublisher {
    public record Presence(CurrentUser user) {}
    public record Signal(CurrentUser sender, String type, tools.jackson.databind.JsonNode data) {}
    static final CloseStatus UNAUTHORIZED = new CloseStatus(4401);
    static final int MAX_FRAME = 64 * 1024;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;
    private final ConcurrentHashMap<Long, List<Peer>> users = new ConcurrentHashMap<>();

    final class Peer {
        final WebSocketSession socket;
        final CurrentUser user;
        final SignalLimit signals = new SignalLimit();
        final AtomicBoolean closed = new AtomicBoolean();
        volatile Instant expiry;
        volatile long pong = System.nanoTime();
        volatile long sending;
        private final ArrayDeque<WebSocketMessage<?>> queue = new ArrayDeque<>();
        private boolean busy;
        private int queued;

        Peer(WebSocketSession socket, CurrentUser user, Instant expiry) {
            this.socket = socket;
            this.user = user;
            this.expiry = expiry;
        }

        boolean active() {
            return !closed.get() && socket.isOpen() && expiry.isAfter(Instant.now());
        }

        void enqueue(WebSocketMessage<?> frame) {
            if (!active()) return;
            synchronized (queue) {
                int size = frame.getPayloadLength();
                if (size <= MAX_FRAME && queue.size() < 64 && queued + size <= 256 * 1024) {
                    queue.addLast(frame);
                    queued += size;
                    if (!busy) {
                        busy = true;
                        Thread.startVirtualThread(this::drain);
                    }
                    return;
                }
            }
            close(CloseStatus.SESSION_NOT_RELIABLE);
        }

        private void drain() {
            try {
                while (active()) {
                    WebSocketMessage<?> frame;
                    synchronized (queue) {
                        frame = queue.pollFirst();
                        if (frame == null) {
                            busy = false;
                            return;
                        }
                        queued -= frame.getPayloadLength();
                    }
                    sending = System.nanoTime();
                    socket.sendMessage(frame);
                    sending = 0;
                }
            } catch (IOException | RuntimeException e) {
                close(CloseStatus.SERVER_ERROR);
            }
        }

        void close(CloseStatus status) {
            if (!closed.compareAndSet(false, true)) return;
            users.computeIfPresent(user.userId(), (id, peers) -> {
                var remaining = peers.stream().filter(p -> p != this).toList();
                return remaining.isEmpty() ? null : remaining;
            });
            Thread.startVirtualThread(() -> {
                try {
                    if (socket.isOpen()) socket.close(status);
                } catch (IOException ignored) {
                    // Transport already gone.
                } finally {
                    // Revocation may run in an after-commit callback that still owns a JDBC connection.
                    events.publishEvent(new Presence(user));
                }
            });
        }
    }

    Peer register(WebSocketSession socket, CurrentUser user, Instant expiry) {
        Peer peer = new Peer(socket, user, expiry);
        socket.getAttributes().put("chat.peer", peer);
        AtomicReference<Peer> oldest = new AtomicReference<>();
        users.compute(user.userId(), (id, current) -> {
            var next = new java.util.ArrayList<Peer>();
            if (current != null) next.addAll(current);
            if (next.size() >= 5) oldest.set(next.removeFirst());
            next.add(peer);
            return List.copyOf(next);
        });
        if (oldest.get() != null) oldest.get().close(CloseStatus.POLICY_VIOLATION);
        events.publishEvent(new Presence(user));
        return peer;
    }

    @Override
    public boolean online(CurrentUser user) {
        return users.getOrDefault(user.userId(), List.of()).stream()
                .anyMatch(p -> p.user.equals(user) && p.active());
    }

    @Override
    public void publishToUsers(Collection<Long> recipients, RealtimeEvent<?> event) {
        var frame = frame(event);
        for (long id : recipients) users.getOrDefault(id, List.of()).forEach(p -> p.enqueue(frame));
    }

    @Override
    public void publishToSession(CurrentUser user, RealtimeEvent<?> event) {
        var frame = frame(event);
        users.getOrDefault(user.userId(), List.of()).stream()
                .filter(p -> p.user.equals(user)).forEach(p -> p.enqueue(frame));
    }

    TextMessage frame(RealtimeEvent<?> event) {
        return new TextMessage(json.writeValueAsBytes(event));
    }

    @EventListener
    @org.springframework.core.annotation.Order(0)
    public void chat(MessageSendService.Delivery delivery) {
        publishToUsers(delivery.recipients(), delivery.event());
    }

    @EventListener
    public void group(GroupEventDtos.Delivery delivery) {
        publishToUsers(delivery.recipients(), delivery.event());
    }

    @TransactionalEventListener
    public void revoke(SessionService.Revoked event) {
        for (var peer : users.getOrDefault(event.userId(), List.of())) {
            var id = peer.user.sessionId();
            if ((event.sessionId() == null || event.sessionId().equals(id)) && !id.equals(event.exceptSessionId())) {
                peer.close(UNAUTHORIZED);
            }
        }
    }

    @Scheduled(fixedRate = 20000)
    public void ping() {
        users.values().forEach(peers -> peers.forEach(p -> p.enqueue(new PingMessage())));
    }

    public int connectionCount() {
        return users.values().stream().mapToInt(List::size).sum();
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    public void logConnections() {
        log.info("WebSocket connections={}", connectionCount());
    }

    @Scheduled(fixedRate = 1000)
    public void expire() {
        long now = System.nanoTime();
        users.values().forEach(peers -> peers.forEach(p -> {
            long sending = p.sending;
            if (!p.active()) p.close(UNAUTHORIZED);
            else if (now - p.pong > 40_000_000_000L || sending != 0 && now - sending > 10_000_000_000L) {
                p.close(CloseStatus.SESSION_NOT_RELIABLE);
            }
        }));
    }
}
