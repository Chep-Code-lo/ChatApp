package com.example.chatapp.chat.service;

import com.example.chatapp.call.service.CallService;
import com.example.chatapp.chat.dto.DirectCallDto.Action;
import com.example.chatapp.chat.dto.DirectCallDto.Call;
import com.example.chatapp.chat.dto.DirectCallDto.Signal;
import com.example.chatapp.chat.repository.DirectCallRepository;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.realtime.SocketRegistry;
import java.util.Set;
import tools.jackson.databind.json.JsonMapper;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/** Compatibility adapter. Only CallService changes calls and owns their deadlines. */
@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class DirectCallService {
    public record Relay(long user, String session, Signal signal) {}

    private final DirectChatService chat;
    private final DirectCallRepository calls;
    private final CallService control;
    private final JsonMapper json;

    public Call start(CurrentUser user, long conversation, UUID request) {
        long peer = chat.conversation(user.userId(), conversation).peer().userId();
        try {
            long id = control.create(user, peer, request).call().id();
            return view(user.userId(), id);
        } catch (ApiException ex) {
            throw switch (ex.getCode()) {
                case "CALLER_BUSY", "CALLEE_BUSY" -> conflict("CALL_BUSY");
                case "CONFLICT" -> conflict("CALL_CLIENT_ID_CONFLICT");
                default -> ex;
            };
        }
    }

    public Call get(long user, long id) {
        control.detail(user, id);
        return view(user, id);
    }

    private Call view(long user, long id) {
        return calls.call(id, user).orElseThrow(DirectCallService::notFound);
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
        var current = control.detail(user.userId(), id);
        boolean caller = user.userId() == current.callerId();
        if ((caller || current.acceptedSessionId() != null) && !current.selected(user)) throw notFound();
        if (action == Action.ACCEPT && !caller && current.live()) return view(user.userId(), id);
        switch (action) {
            case CONNECTED, FAILED -> control.mediaState(user, id, action.name());
            default -> control.change(user, id, CallService.Action.valueOf(action.name()));
        }
        return view(user.userId(), id);
    }

    public Relay relay(CurrentUser user, Signal signal) {
        if (signal.kind() == null || signal.payload() == null || signal.payload().length() > 20_000
                || signal.payload().isBlank() || !Set.of("OFFER", "ANSWER", "ICE").contains(signal.kind())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CALL_SIGNAL", "Tín hiệu cuộc gọi không hợp lệ");
        }
        var data = json.createObjectNode().put("callId", Long.toString(signal.callId()));
        String type;
        if ("ICE".equals(signal.kind())) {
            var candidate = json.readTree(signal.payload());
            data.set("candidate", candidate.path("candidate"));
            data.put("sdpMid", candidate.path("mid").asString(""));
            data.set("sdpMLineIndex", candidate.path("line"));
            type = "call.ice-candidate";
        } else {
            data.put("sdp", signal.payload());
            type = "OFFER".equals(signal.kind()) ? "call.offer" : "call.answer";
        }
        var peer = control.relay(new SocketRegistry.Signal(user, type, data));
        if (peer == null) throw notFound();
        return new Relay(peer.userId(), peer.sessionId().toString(), signal);
    }

    private static ApiException conflict(String code) {
        return new ApiException(HttpStatus.CONFLICT, code, "Không thể thực hiện thao tác cuộc gọi");
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "CALL_NOT_FOUND", "Không tìm thấy cuộc gọi");
    }
}
