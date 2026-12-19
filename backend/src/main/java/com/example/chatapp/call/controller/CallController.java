package com.example.chatapp.call.controller;

import com.example.chatapp.call.repository.CallRepository.Call;
import com.example.chatapp.call.service.CallService;
import com.example.chatapp.call.service.CallService.Action;
import com.example.chatapp.common.security.CurrentUser;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/calls")
@RequiredArgsConstructor
public class CallController {
    private final CallService calls;
    public record Start(String calleeId, String clientCallId) {}
    public record Result(String callId, String status) {}
    public record Detail(String callId, String callerId, String calleeId, String status, String acceptedBySessionId,
                         String reason, Instant createdAt, Instant expiresAt) {
        static Detail of(Call c) {
            return new Detail(Long.toString(c.id()), Long.toString(c.callerId()), Long.toString(c.calleeId()),
                    c.status(), c.acceptedSessionId(), c.endReason(), c.createdAt().toInstant(ZoneOffset.UTC),
                    c.ringExpiresAt().toInstant(ZoneOffset.UTC));
        }
    }

    @PostMapping
    public ResponseEntity<Result> start(@AuthenticationPrincipal CurrentUser user, @RequestBody Start body) {
        if (body.calleeId() == null || body.clientCallId() == null || !body.calleeId().matches("[1-9][0-9]{0,18}")) {
            throw CallService.invalid();
        }
        UUID key;
        long callee;
        try {
            key = UUID.fromString(body.clientCallId());
            callee = Long.parseLong(body.calleeId());
        } catch (IllegalArgumentException ex) {
            throw CallService.invalid();
        }
        if (!key.toString().equalsIgnoreCase(body.clientCallId())) throw CallService.invalid();
        var result = calls.create(user, callee, key);
        return ResponseEntity.status(result.created() ? 201 : 200)
                .body(new Result(Long.toString(result.call().id()), result.call().status()));
    }

    @GetMapping("/{callId}")
    public Detail detail(@AuthenticationPrincipal CurrentUser user, @PathVariable long callId) {
        return Detail.of(calls.detail(user.userId(), callId));
    }

    @PostMapping("/{callId}/{action:accept|reject|cancel|end}")
    public Detail change(@AuthenticationPrincipal CurrentUser user, @PathVariable long callId,
                         @PathVariable String action) {
        return Detail.of(calls.change(user, callId, Action.valueOf(action.toUpperCase(java.util.Locale.ROOT))));
    }
}
