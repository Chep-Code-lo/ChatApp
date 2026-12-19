package com.example.chatapp.chat.controller;

<<<<<<< HEAD
import com.example.chatapp.chat.dto.ConversationDto.Direct;
import com.example.chatapp.chat.dto.ConversationDto.Summary;
import com.example.chatapp.chat.service.ConversationService;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.ApiException;
=======
import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import com.example.chatapp.chat.dto.ConversationDto.Detail;
import com.example.chatapp.chat.dto.ConversationDto.Direct;
import com.example.chatapp.chat.dto.ConversationDto.History;
import com.example.chatapp.chat.dto.ConversationDto.Read;
import com.example.chatapp.chat.dto.ConversationDto.Summary;
import com.example.chatapp.chat.service.ConversationService;
import com.example.chatapp.common.dto.CursorPage;
>>>>>>> main
import com.example.chatapp.common.security.AuthenticatedUser;
import com.example.chatapp.common.security.CurrentUser;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
<<<<<<< HEAD
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/conversations")
=======
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
>>>>>>> main
public class ConversationController {
    private final ConversationService service;

    public ConversationController(ConversationService service) {
        this.service = service;
    }

<<<<<<< HEAD
    @PostMapping("/direct")
    public ResponseEntity<Summary> open(@AuthenticatedUser CurrentUser user, @RequestBody Direct request) {
        var opened = service.open(requireUser(user), request.userId());
        return ResponseEntity.status(opened.created() ? HttpStatus.CREATED : HttpStatus.OK)
                .body(opened.conversation());
    }

    @GetMapping
=======
    @PostMapping("/conversations/direct")
    public ResponseEntity<Detail> open(@AuthenticatedUser CurrentUser user, @RequestBody Direct request) {
        var result = service.open(user.userId(), request.userId());
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.conversation());
    }

    @GetMapping("/conversations")
>>>>>>> main
    public CursorPage<Summary> list(@AuthenticatedUser CurrentUser user,
                                    @RequestParam(required = false) String keyword,
                                    @RequestParam(required = false) String cursor,
                                    @RequestParam(defaultValue = "20") int limit) {
<<<<<<< HEAD
        return service.list(requireUser(user), keyword, cursor, limit);
    }

    private static long requireUser(CurrentUser user) {
        if (user == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Bạn cần đăng nhập");
        }
        return user.userId();
=======
        return service.list(user.userId(), keyword, cursor, limit);
    }

    @GetMapping("/conversations/{conversationId}")
    public Detail detail(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId) {
        return service.detail(user.userId(), conversationId);
    }

    @PutMapping("/conversations/{conversationId}/read")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void read(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId, @RequestBody Read request) {
        service.read(user.userId(), conversationId, request.lastReadMessageId());
    }

    @GetMapping("/conversations/{conversationId}/messages")
    public History history(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId,
                           @RequestParam(required = false) String before,
                           @RequestParam(required = false) String after,
                           @RequestParam(defaultValue = "30") int limit) {
        return service.history(user.userId(), conversationId, before, after, limit);
    }

    @GetMapping("/conversations/{conversationId}/messages/search")
    public CursorPage<Message> search(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId,
                                      @RequestParam String keyword, @RequestParam(required = false) String cursor,
                                      @RequestParam(defaultValue = "20") int limit) {
        return service.search(user.userId(), conversationId, keyword, cursor, limit);
    }

    @GetMapping("/messages/{messageId}")
    public Message message(@AuthenticatedUser CurrentUser user, @PathVariable long messageId) {
        return service.message(user.userId(), messageId);
>>>>>>> main
    }
}
