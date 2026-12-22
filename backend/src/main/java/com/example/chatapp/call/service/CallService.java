package com.example.chatapp.call.service;

import com.example.chatapp.call.repository.CallRepository;
import com.example.chatapp.call.repository.CallRepository.Call;
import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.realtime.RealtimePublisher;
import com.example.chatapp.realtime.SocketRegistry;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.JsonNode;

@Service
@Slf4j
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class CallService {
    public enum Action { ACCEPT, REJECT, CANCEL, END }
    public record Started(Call call, boolean created) {}
    public record Delivery(List<Long> recipients, CurrentUser target, RealtimeEvent<?> event) {}
    public record Incoming(long callee, String id, String name) {}
    public record StopRinging(long callee, long id) {}
    public record StateChanged(long caller, long callee, long callId) {}
    public interface ControlChannel {
        boolean online(CurrentUser user);
    }
    private final ObjectProvider<ControlChannel> legacyControl;
    private final CallRepository calls;
    private final RealtimePublisher sockets;
    private final ApplicationEventPublisher events;

    public Started create(CurrentUser caller, long callee, UUID key) {
        long me = caller.userId();
        if (me == callee || callee < 1) throw invalid();
        boolean active = calls.lockUsers(me, callee);
        var previous = calls.replay(me, key.toString());
        if (previous.isPresent()) {
            Call old = previous.get();
            if (old.calleeId() != callee) throw conflict("CONFLICT");
            return new Started(expire(old) ? find(me, old.id()) : old, false);
        }
        if (!active || !calls.friends(me, callee)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Chỉ có thể gọi cho bạn bè.");
        }
        var busy = calls.busy(me, callee);
        if (busy.contains(me)) throw conflict("CALLER_BUSY");
        if (busy.contains(callee)) throw conflict("CALLEE_BUSY");
        long id = calls.create(caller, callee, key.toString());
        Call call = find(me, id);
        var profile = calls.caller(me);
        events.publishEvent(new Delivery(List.of(callee), null, RealtimeEvent.of("call.incoming",
                Map.of("callId", Long.toString(id), "caller", profile,
                        "expiresAt", call.ringExpiresAt().toInstant(ZoneOffset.UTC)))));
        events.publishEvent(new Incoming(callee, Long.toString(id), profile.displayName()));
        changed(call);
        return new Started(call, true);
    }

    public Call detail(long user, long id) {
        var call = find(user, id);
        return expire(call) ? find(user, id) : call;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED, noRollbackFor = ApiException.class)
    public Call change(CurrentUser user, long id, Action action) {
        Call c = find(user.userId(), id);
        boolean caller = c.callerId() == user.userId();
        if (expire(c)) throw conflict("INVALID_CALL_STATE");
        boolean ringing = c.status().equals("RINGING");
        switch (action) {
            case ACCEPT -> {
                require(!caller && ringing);
                calls.accept(id, user.sessionId());
                reconcile(find(user.userId(), id));
                broadcast(c, "call.accepted", Map.of("callId", Long.toString(id),
                        "acceptedBySessionId", user.sessionId().toString()));
            }
            case REJECT, CANCEL -> {
                boolean reject = action == Action.REJECT;
                require(caller != reject && (reject || c.selected(user)));
                String result = reject ? "REJECTED" : "CANCELLED";
                if (result.equals(c.status())) return c;
                require(ringing);
                calls.finish(id, result, null);
                broadcast(c, reject ? "call.rejected" : "call.cancelled", Map.of("callId", Long.toString(id)));
            }
            case END -> {
                require(c.selected(user));
                if ("ENDED".equals(c.status()) && "HANGUP".equals(c.endReason())) return c;
                require(c.live());
                end(c, "ENDED", "HANGUP");
            }
        }
        return find(user.userId(), id);
    }

    @EventListener
    public void signal(SocketRegistry.Signal signal) {
        relay(signal);
    }

    public CurrentUser relay(SocketRegistry.Signal signal) {
        JsonNode data = signal.data();
        String id = data.path("callId").asString("");
        long number;
        try {
            number = Long.parseLong(id);
        } catch (NumberFormatException ex) {
            return null;
        }
        CurrentUser sender = signal.sender();
        Call call = calls.find(number, sender.userId(), true).orElse(null);
        if (call == null || !call.live() || !call.selected(sender) || expire(call)
                || call.callerSessionId() == null || call.acceptedSessionId() == null) return null;
        boolean caller = sender.userId() == call.callerId();
        if (signal.type().equals("call.media-state")) {
            report(call, caller, data.path("state").asString(""));
            return null;
        }
        Map<String, Object> payload;
        switch (signal.type()) {
            case "call.offer", "call.answer" -> {
                if (caller != signal.type().equals("call.offer") || !text(data, "sdp")) return null;
                payload = Map.of("callId", id, "sdp", data.get("sdp").asString());
            }
            case "call.ice-candidate" -> {
                var index = data.path("sdpMLineIndex");
                if (!text(data, "candidate") || !data.path("sdpMid").isString()
                        || !index.isIntegralNumber() || !index.canConvertToInt() || index.asInt() < 0) return null;
                payload = Map.of("callId", id, "candidate", data.get("candidate").asString(),
                        "sdpMid", data.get("sdpMid").asString(), "sdpMLineIndex", index.asInt());
            }
            default -> { return null; }
        }
        CurrentUser target = caller ? call.callee() : call.caller();
        events.publishEvent(new Delivery(List.of(), target, RealtimeEvent.of(signal.type(), payload)));
        return target;
    }

    private static boolean text(JsonNode data, String field) {
        return data.path(field).isString() && !data.get(field).asString().isBlank();
    }

    public void mediaState(CurrentUser user, long id, String state) {
        Call c = find(user.userId(), id);
        require(c.selected(user) && c.live() && c.timeout() == null);
        if (!"CONNECTED".equals(state) && !"FAILED".equals(state)) throw invalid();
        report(c, user.userId() == c.callerId(), state);
    }

    private void report(Call c, boolean caller, String state) {
        if (state.equals("FAILED")) {
            calls.report(c.id(), caller, state, false);
            end(c, "FAILED", "CONNECTION_FAILED");
        } else if (state.equals("CONNECTED") && c.status().equals("ACCEPTED")) {
            boolean both = "CONNECTED".equals(caller ? c.calleeMediaState() : c.callerMediaState());
            calls.report(c.id(), caller, state, both);
            if (both) broadcast(c, "call.connected", Map.of("callId", Long.toString(c.id()), "status", "CONNECTED"));
        }
    }

    @EventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void presence(SocketRegistry.Presence presence) {
        calls.active(presence.user().userId()).filter(c -> c.selected(presence.user())).ifPresent(this::reconcile);
    }

    private void reconcile(Call c) {
        if (expire(c)) return;
        boolean connected = c.callerSessionId() != null && c.acceptedSessionId() != null
                && online(c.caller()) && online(c.callee());
        if (connected == (c.controlLostAt() != null)) calls.control(c.id(), connected);
    }

    @Scheduled(fixedDelay = 1000)
    public void deadlines() {
        calls.due().forEach(this::expire);
    }

    @EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    public void recoverControl() {
        // A process restart loses all sockets. Preserve any earlier disconnect deadline.
        calls.liveAtStartup().forEach(this::reconcile);
    }

    private boolean expire(Call c) {
        String reason = c.timeout();
        if (reason == null) return false;
        end(c, switch (reason) {
            case "TIMEOUT" -> "MISSED";
            case "DISCONNECTED" -> "ENDED";
            default -> "FAILED";
        }, reason);
        return true;
    }

    private boolean online(CurrentUser user) {
        return sockets.online(user) || legacyControl.stream().anyMatch(channel -> channel.online(user));
    }

    private void end(Call call, String status, String reason) {
        calls.finish(call.id(), status, reason);
        ended(call, status, reason);
    }

    private void ended(Call call, String status, String reason) {
        broadcast(call, "call.ended", Map.of("callId", Long.toString(call.id()), "reason", reason, "status", status));
    }

    private void changed(Call call) {
        events.publishEvent(new StateChanged(call.callerId(), call.calleeId(), call.id()));
    }

    private void broadcast(Call call, String type, Object data) {
        if ("RINGING".equals(call.status())) {
            events.publishEvent(new StopRinging(call.calleeId(), call.id()));
        }
        changed(call);
        events.publishEvent(new Delivery(List.of(call.callerId(), call.calleeId()), null, RealtimeEvent.of(type, data)));
    }

    @TransactionalEventListener
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void deliver(Delivery delivery) {
        if ("call.ended".equals(delivery.event().type()) && delivery.event().data() instanceof Map<?, ?> result) {
            log.info("Call finished status={} reason={}", result.get("status"), result.get("reason"));
        }
        if (delivery.target() != null) sockets.publishToSession(delivery.target(), delivery.event());
        else sockets.publishToUsers(delivery.recipients(), delivery.event());
    }

    private Call find(long user, long id) {
        return calls.find(id, user, true).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy cuộc gọi."));
    }

    private static void require(boolean valid) {
        if (!valid) throw conflict("INVALID_CALL_STATE");
    }

    private static ApiException conflict(String code) {
        return new ApiException(HttpStatus.CONFLICT, code, "Không thể thực hiện thao tác cuộc gọi.");
    }

    public static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Dữ liệu cuộc gọi không hợp lệ.");
    }
}
