package com.example.chatapp.chat.controller;

import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import com.example.chatapp.chat.dto.ChatMessageDto.Send;
import com.example.chatapp.chat.service.MessageSendService;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.AuthenticatedUser;
import com.example.chatapp.common.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ChatMessageController {
    private final MessageSendService service;

    public ChatMessageController(MessageSendService service) {
        this.service = service;
    }

    @PostMapping("/api/v1/conversations/{conversationId}/messages")
    public ResponseEntity<Message> send(@AuthenticatedUser CurrentUser user,
                                        @PathVariable long conversationId, @RequestBody Send request) {
        if (user == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Bạn cần đăng nhập");
        }
        var result = service.send(user.userId(), conversationId, request);
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.message());
    }
}
