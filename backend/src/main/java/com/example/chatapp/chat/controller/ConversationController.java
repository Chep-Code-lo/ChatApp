package com.example.chatapp.chat.controller;

import com.example.chatapp.chat.dto.ConversationDto.Direct;
import com.example.chatapp.chat.dto.ConversationDto.Summary;
import com.example.chatapp.chat.service.ConversationService;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.AuthenticatedUser;
import com.example.chatapp.common.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/conversations")
public class ConversationController {
    private final ConversationService service;

    public ConversationController(ConversationService service) {
        this.service = service;
    }

    @PostMapping("/direct")
    public ResponseEntity<Summary> open(@AuthenticatedUser CurrentUser user, @RequestBody Direct request) {
        var opened = service.open(requireUser(user), request.userId());
        return ResponseEntity.status(opened.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(opened.conversation());
    }

    @GetMapping
    public CursorPage<Summary> list(@AuthenticatedUser CurrentUser user,
                                    @RequestParam(required = false) String keyword,
                                    @RequestParam(required = false) String cursor,
                                    @RequestParam(defaultValue = "20") int limit) {
        return service.list(requireUser(user), keyword, cursor, limit);
    }

    private static long requireUser(CurrentUser user) {
        if (user == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Bạn cần đăng nhập");
        }
        return user.userId();
    }
}
