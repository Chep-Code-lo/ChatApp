package com.example.chatapp.chat.controller;

import com.example.chatapp.chat.dto.DirectCallDto.Call;
import com.example.chatapp.chat.dto.DirectCallDto.Start;
import com.example.chatapp.chat.dto.DirectCallDto.Update;
import com.example.chatapp.chat.service.DirectCallService;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.AuthenticatedUser;
import com.example.chatapp.common.security.CurrentUser;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/direct-chat")
public class DirectCallController {
    private final DirectCallService calls;

    public DirectCallController(DirectCallService calls) {
        this.calls = calls;
    }

    @PostMapping("/conversations/{id}/calls")
    public Call start(@AuthenticatedUser CurrentUser user, @PathVariable long id, @Valid @RequestBody Start input) {
        return calls.start(require(user), id, input.clientCallId());
    }

    @GetMapping("/conversations/{id}/calls")
    public CursorPage<Call> history(@AuthenticatedUser CurrentUser user, @PathVariable long id,
                                   @RequestParam(defaultValue = "9223372036854775807") long before,
                                   @RequestParam(defaultValue = "30") int limit) {
        return calls.history(require(user).userId(), id, before, limit);
    }

    @GetMapping("/calls/active")
    public ResponseEntity<Call> active(@AuthenticatedUser CurrentUser user) {
        Call call = calls.active(require(user).userId());
        return call == null ? ResponseEntity.noContent().build() : ResponseEntity.ok(call);
    }

    @GetMapping("/calls/{id}")
    public Call get(@AuthenticatedUser CurrentUser user, @PathVariable long id) {
        return calls.get(require(user).userId(), id);
    }

    @PostMapping("/calls/{id}")
    public Call update(@AuthenticatedUser CurrentUser user, @PathVariable long id, @Valid @RequestBody Update input) {
        return calls.update(require(user), id, input.action());
    }

    private static CurrentUser require(CurrentUser user) {
        if (user == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Bạn cần đăng nhập");
        }
        return user;
    }
}
