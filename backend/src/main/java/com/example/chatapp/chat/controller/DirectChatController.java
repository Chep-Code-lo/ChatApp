package com.example.chatapp.chat.controller;

import com.example.chatapp.chat.dto.DirectChatDto.Conversation;
import com.example.chatapp.chat.dto.DirectChatDto.Message;
import com.example.chatapp.chat.dto.DirectChatDto.Open;
import com.example.chatapp.chat.dto.DirectChatDto.Person;
import com.example.chatapp.chat.dto.DirectChatDto.Read;
import com.example.chatapp.chat.dto.DirectChatDto.Send;
import com.example.chatapp.chat.service.DirectChatService;
import com.example.chatapp.chat.service.DirectVoiceService;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.AuthenticatedUser;
import com.example.chatapp.common.security.CurrentUser;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/direct-chat")
public class DirectChatController {
    private final DirectChatService chat;
    private final DirectVoiceService voice;

    public DirectChatController(DirectChatService chat, DirectVoiceService voice) {
        this.chat = chat;
        this.voice = voice;
    }

    @GetMapping("/users")
    public CursorPage<Person> users(@AuthenticatedUser CurrentUser user,
                                   @RequestParam(required = false) String q,
                                   @RequestParam(required = false) String after,
                                   @RequestParam(defaultValue = "30") int limit) {
        return chat.users(userId(user), q, after, limit);
    }

    @GetMapping("/conversations")
    public CursorPage<Conversation> conversations(@AuthenticatedUser CurrentUser user,
                                                   @RequestParam(required = false) String q,
                                                   @RequestParam(required = false) String before,
                                                   @RequestParam(defaultValue = "30") int limit) {
        return chat.conversations(userId(user), q, before, limit);
    }

    @PostMapping("/conversations")
    public Conversation open(@AuthenticatedUser CurrentUser user, @Valid @RequestBody Open input) {
        return chat.open(userId(user), input.peerId());
    }

    @GetMapping("/conversations/{id}")
    public Conversation conversation(@AuthenticatedUser CurrentUser user, @PathVariable long id) {
        return chat.conversation(userId(user), id);
    }

    @GetMapping("/conversations/{id}/messages")
    public CursorPage<Message> messages(@AuthenticatedUser CurrentUser user, @PathVariable long id,
                                       @RequestParam(required = false) String before,
                                       @RequestParam(required = false) String after,
                                       @RequestParam(required = false) String q,
                                       @RequestParam(defaultValue = "30") int limit) {
        return chat.messages(userId(user), id, before, after, q, limit);
    }

    @GetMapping("/conversations/{id}/messages/{messageId}")
    public Message message(@AuthenticatedUser CurrentUser user, @PathVariable long id, @PathVariable long messageId) {
        return chat.message(userId(user), id, messageId);
    }

    @GetMapping("/messages/search")
    public CursorPage<Message> searchMessages(@AuthenticatedUser CurrentUser user, @RequestParam String q,
                                             @RequestParam(required = false) String before,
                                             @RequestParam(defaultValue = "30") int limit) {
        return chat.searchMessages(userId(user), q, before, limit);
    }

    @PostMapping("/conversations/{id}/messages")
    public Message send(@AuthenticatedUser CurrentUser user, @PathVariable long id, @Valid @RequestBody Send input) {
        return chat.send(userId(user), id, input);
    }

    @PostMapping("/conversations/{id}/read")
    public Conversation read(@AuthenticatedUser CurrentUser user, @PathVariable long id, @Valid @RequestBody Read input) {
        return chat.read(userId(user), id, input.messageId());
    }

    /** Legacy DIRECT clients only. New clients upload at /files before sending a message. */
    @Deprecated
    @PostMapping(path = "/conversations/{id}/voice", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Message voice(@AuthenticatedUser CurrentUser user, @PathVariable long id,
                         @RequestParam UUID clientMessageId, @RequestPart MultipartFile audio) {
        return voice.send(userId(user), id, clientMessageId, audio);
    }

    /** Legacy DIRECT playback until authenticated file content is available. */
    @Deprecated
    @GetMapping("/conversations/{id}/messages/{messageId}/audio")
    public ResponseEntity<Resource> audio(@AuthenticatedUser CurrentUser user, @PathVariable long id,
                                          @PathVariable long messageId) {
        var playback = voice.playback(userId(user), id, messageId);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.parseMediaType(playback.mimeType()))
                .body(playback.resource());
    }

    private static long userId(CurrentUser user) {
        if (user == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Bạn cần đăng nhập");
        }
        return user.userId();
    }
}
