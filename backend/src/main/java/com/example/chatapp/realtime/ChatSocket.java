package com.example.chatapp.realtime;

import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.common.security.AccessTokenVerifier;
import com.example.chatapp.common.security.CurrentUser;
import com.nimbusds.jwt.SignedJWT;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.*;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class ChatSocket extends TextWebSocketHandler {
    private static final Set<String> SIGNALS = Set.of("call.offer", "call.answer",
            "call.ice-candidate", "call.media-state");
    private final SocketRegistry registry;
    private final AccessTokenVerifier verifier;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;

    @Override
    public void afterConnectionEstablished(WebSocketSession socket) throws Exception {
        socket.setTextMessageSizeLimit(SocketRegistry.MAX_FRAME);
        socket.setBinaryMessageSizeLimit(SocketRegistry.MAX_FRAME);
        String header = socket.getHandshakeHeaders().getFirst(HttpHeaders.AUTHORIZATION);
        if (!(socket.getPrincipal() instanceof Authentication auth)
                || !(auth.getPrincipal() instanceof CurrentUser user)
                || header == null || !header.regionMatches(true, 0, "Bearer ", 0, 7)) {
            socket.close(SocketRegistry.UNAUTHORIZED);
            return;
        }
        String token = header.substring(7).trim();
        // Security has verified the handshake. Re-check after registration to cover concurrent logout.
        try {
            var peer = registry.register(socket, user, expiry(token));
            if (!user.equals(verifier.verify(token)) || !peer.active()) peer.close(SocketRegistry.UNAUTHORIZED);
        } catch (Exception ex) {
            var peer = peer(socket);
            if (peer != null) peer.close(SocketRegistry.UNAUTHORIZED);
            else socket.close(SocketRegistry.UNAUTHORIZED);
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession socket, TextMessage message) {
        var peer = peer(socket);
        if (peer == null || !peer.active()) return;
        if (!peer.signals.allow()) {
            peer.close(CloseStatus.POLICY_VIOLATION);
            return;
        }
        if (message.asBytes().length > SocketRegistry.MAX_FRAME) {
            peer.close(CloseStatus.TOO_BIG_TO_PROCESS);
            return;
        }
        JsonNode body;
        try {
            body = json.readTree(message.getPayload());
        } catch (tools.jackson.core.JacksonException ex) {
            peer.close(CloseStatus.BAD_DATA);
            return;
        }
        String type = body.path("type").asString("");
        JsonNode data = body.path("data");
        if (type.equals("auth.refresh")) {
            try {
                String token = data.path("accessToken").asString("");
                if (!peer.user.equals(verifier.verify(token)) || !peer.active()) {
                    peer.close(SocketRegistry.UNAUTHORIZED);
                    return;
                }
                Instant expires = expiry(token);
                if (!expires.isAfter(Instant.now())) throw new IllegalArgumentException();
                peer.expiry = expires;
                peer.enqueue(registry.frame(RealtimeEvent.of("auth.refreshed", Map.of("expiresAt", expires))));
            } catch (Exception ex) {
                peer.close(SocketRegistry.UNAUTHORIZED);
            }
        } else if (SIGNALS.contains(type) && data.isObject()) {
            events.publishEvent(new SocketRegistry.Signal(peer.user, type, data));
        }
    }

    private static Instant expiry(String token) throws java.text.ParseException {
        return SignedJWT.parse(token).getJWTClaimsSet().getExpirationTime().toInstant();
    }

    @Override
    protected void handlePongMessage(WebSocketSession socket, PongMessage message) {
        var peer = peer(socket);
        if (peer != null) peer.pong = System.nanoTime();
    }

    @Override
    public void afterConnectionClosed(WebSocketSession socket, CloseStatus status) {
        var peer = peer(socket);
        if (peer != null) peer.close(status);
    }

    @Override
    public void handleTransportError(WebSocketSession socket, Throwable error) {
        var peer = peer(socket);
        if (peer != null) peer.close(CloseStatus.SERVER_ERROR);
    }

    private static SocketRegistry.Peer peer(WebSocketSession socket) {
        return (SocketRegistry.Peer) socket.getAttributes().get("chat.peer");
    }
}
