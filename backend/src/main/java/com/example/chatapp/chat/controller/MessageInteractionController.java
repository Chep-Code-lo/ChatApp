package com.example.chatapp.chat.controller;

import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import com.example.chatapp.chat.dto.MessageInteractionDto.ForwardRequest;
import com.example.chatapp.chat.dto.MessageInteractionDto.Reaction;
import com.example.chatapp.chat.dto.MessageInteractionDto.ReactionRequest;
import com.example.chatapp.chat.service.MessageInteractionService;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.AuthenticatedUser;
import com.example.chatapp.common.security.CurrentUser;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/messages/{messageId}")
@RequiredArgsConstructor
public class MessageInteractionController {
    private final MessageInteractionService service;

    @PostMapping("/forwards")
    public ResponseEntity<CursorPage<Message>> forward(@AuthenticatedUser CurrentUser user,
                                                         @PathVariable long messageId,
                                                         @RequestBody ForwardRequest request) {
        var result = service.forward(userId(user), messageId, request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(CursorPage.of(result.messages(), null));
    }

    @PutMapping("/reactions/me")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void put(@AuthenticatedUser CurrentUser user, @PathVariable long messageId,
                    @RequestBody ReactionRequest request) {
        service.react(userId(user), messageId, request);
    }

    @DeleteMapping("/reactions/me")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@AuthenticatedUser CurrentUser user, @PathVariable long messageId) {
        service.removeReaction(userId(user), messageId);
    }

    @GetMapping("/reactions")
    public CursorPage<Reaction> list(@AuthenticatedUser CurrentUser user, @PathVariable long messageId,
                                     @RequestParam(required = false) String cursor,
                                     @RequestParam(defaultValue = "20") int limit) {
        return service.reactions(userId(user), messageId, cursor, limit);
    }

    private static long userId(CurrentUser user) {
        if (user == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Bạn cần đăng nhập");
        }
        return user.userId();
    }
}
