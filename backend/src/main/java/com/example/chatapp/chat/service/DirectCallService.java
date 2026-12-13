package com.example.chatapp.chat.service;

import com.example.chatapp.chat.dto.DirectCallDto.Action;
import com.example.chatapp.chat.dto.DirectCallDto.Call;
import com.example.chatapp.chat.dto.DirectCallDto.Signal;
import com.example.chatapp.chat.repository.DirectCallRepository;
import com.example.chatapp.chat.repository.DirectCallRepository.Control;
import com.example.chatapp.chat.repository.DirectChatRepository;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class DirectCallService {
    public record CallChanged(long caller, long callee, long callId) {}
    public record Relay(long user, String session, Signal signal) {}

    private static final Set<String> ACTIVE = Set.of("RINGING", "ACCEPTED", "CONNECTED");
    private final DirectChatService chat;
    private final DirectChatRepository conversations;
    private final DirectCallRepository calls;
    private final ApplicationEventPublisher events;

    public DirectCallService(DirectChatService chat, DirectChatRepository conversations, DirectCallRepository calls,
                             ApplicationEventPublisher events) {
        this.chat = chat;
        this.conversations = conversations;
        this.calls = calls;
        this.events = events;
    }

    public Call start(CurrentUser user, long conversation, UUID request) {
        long me = user.userId();
        long peer = chat.conversation(me, conversation).peer().userId();
        if (!conversations.lockActiveUser(Math.min(me, peer))
                || !conversations.lockActiveUser(Math.max(me, peer))) {
            throw notFound();
        }
        var replay = calls.replay(me, request.toString());
        if (replay.isPresent()) {
            var existing = replay.get().call();
            if (existing.calleeId() != peer) {
                throw conflict("CALL_CLIENT_ID_CONFLICT");
            }
            return existing;
        }
        if (calls.busy(me, peer)) {
            throw conflict("CALL_BUSY");
        }
        long id = calls.start(me, peer, request.toString(), user.sessionId().toString());
        var call = require(id, me, false).call();
        changed(call);
        return call;
    }

    @Transactional(readOnly = true)
    public Call get(long user, long id) {
        return require(id, user, false).call();
    }

    @Transactional(readOnly = true)
    public Call active(long user) {
        return calls.active(user).orElse(null);
    }

    @Transactional(readOnly = true)
    public CursorPage<Call> history(long user, long conversation, long before, int limit) {
        if (before <= 0 || limit <= 0 || limit > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Tham số phân trang không hợp lệ");
        }
        long peer = chat.conversation(user, conversation).peer().userId();
        var results = calls.history(user, peer, before, limit + 1);
        return results.size() <= limit ? CursorPage.of(results, null) :
                CursorPage.of(results.subList(0, limit), Long.toString(results.get(limit - 1).callId()));
    }

    public Call update(CurrentUser user, long id, Action action) {
        Control control = require(id, user.userId(), true);
        Call call = control.call();
        boolean caller = call.callerId() == user.userId();
        String session = user.sessionId().toString();
        if (calls.expired(id)) {
            expire(control);
            return require(id, user.userId(), false).call();
        }
        if (caller && !session.equals(control.callerSession())
                || !caller && control.calleeSession() != null && !session.equals(control.calleeSession())) {
            throw notFound();
        }
        String status = call.status();
        switch (action) {
            case ACCEPT -> {
                ensure(!caller && ("RINGING".equals(status) || "ACCEPTED".equals(status)
                        || "CONNECTED".equals(status)));
                if (!"RINGING".equals(status)) {
                    return call;
                }
                calls.accept(id, session);
            }
            case REJECT -> {
                ensure(!caller && ("RINGING".equals(status) || "REJECTED".equals(status)));
                if ("REJECTED".equals(status)) {
                    return call;
                }
                calls.end(id, "REJECTED", null);
            }
            case CANCEL -> {
                ensure(caller && ("RINGING".equals(status) || "CANCELLED".equals(status)));
                if ("CANCELLED".equals(status)) {
                    return call;
                }
                calls.end(id, "CANCELLED", null);
            }
            case CONNECTED -> {
                ensure("ACCEPTED".equals(status) || "CONNECTED".equals(status));
                if ("CONNECTED".equals(status)) {
                    return call;
                }
                calls.mediaConnected(id, caller, "CONNECTED".equals(caller ? control.calleeMedia() : control.callerMedia()));
            }
            case FAILED, END -> {
                if (!ACTIVE.contains(status)) {
                    return call;
                }
                ensure(!"RINGING".equals(status));
                calls.end(id, action == Action.FAILED ? "FAILED" : "ENDED",
                        action == Action.FAILED ? "CONNECTION_FAILED" : "HANGUP");
            }
        }
        Call updated = require(id, user.userId(), false).call();
        changed(updated);
        return updated;
    }

    @Transactional(readOnly = true)
    public Relay relay(CurrentUser user, Signal signal) {
        if (signal.kind() == null || signal.payload() == null || signal.payload().length() > 20_000
                || signal.payload().isBlank() || !Set.of("OFFER", "ANSWER", "ICE").contains(signal.kind())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CALL_SIGNAL", "Tín hiệu cuộc gọi không hợp lệ");
        }
        Control control = require(signal.callId(), user.userId(), false);
        Call call = control.call();
        boolean caller = user.userId() == call.callerId();
        String expected = caller ? control.callerSession() : control.calleeSession();
        String destination = caller ? control.calleeSession() : control.callerSession();
        if (!Set.of("ACCEPTED", "CONNECTED").contains(call.status()) || calls.expired(call.callId())
                || !user.sessionId().toString().equals(expected) || destination == null
                || caller && "ANSWER".equals(signal.kind()) || !caller && "OFFER".equals(signal.kind())) {
            throw notFound();
        }
        return new Relay(caller ? call.calleeId() : call.callerId(), destination, signal);
    }

    public void disconnected(CurrentUser user) {
        calls.control(user.userId(), user.sessionId().toString(), false);
    }

    public void reconnected(CurrentUser user) {
        Call active = calls.active(user.userId()).orElse(null);
        if (active == null) {
            return;
        }
        var control = require(active.callId(), user.userId(), true);
        String expected = active.callerId() == user.userId() ? control.callerSession() : control.calleeSession();
        if (user.sessionId().toString().equals(expected) && !calls.expired(active.callId())) {
            calls.restore(active.callId());
        }
    }

    @Scheduled(fixedDelay = 5_000)
    public void expireCalls() {
        calls.expiredCalls().forEach(this::expire);
    }

    private void expire(Control expired) {
        Call call = expired.call();
        calls.end(call.callId(), "RINGING".equals(call.status()) ? "MISSED" : "FAILED",
                "CONNECTED".equals(call.status()) ? "DISCONNECTED" : "TIMEOUT");
        changed(call);
    }

    private Control require(long id, long user, boolean lock) {
        return calls.call(id, user, lock).orElseThrow(DirectCallService::notFound);
    }

    private void changed(Call call) {
        events.publishEvent(new CallChanged(call.callerId(), call.calleeId(), call.callId()));
    }

    private static void ensure(boolean condition) {
        if (!condition) {
            throw conflict("INVALID_CALL_TRANSITION");
        }
    }

    private static ApiException conflict(String code) {
        return new ApiException(HttpStatus.CONFLICT, code, "Không thể thực hiện thao tác cuộc gọi");
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "CALL_NOT_FOUND", "Không tìm thấy cuộc gọi");
    }
}
