package com.example.chatapp.ai.controller;

import com.example.chatapp.ai.dto.AiDto.*;
import com.example.chatapp.ai.service.AiService;
import com.example.chatapp.common.security.AuthenticatedUser;
import com.example.chatapp.common.security.CurrentUser;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class AiController {
    private final AiService ai;

    @GetMapping("/ai/settings")
    public Settings settings(@AuthenticatedUser CurrentUser user) {
        return ai.settings(user.userId());
    }

    @PutMapping("/ai/settings")
    public Settings save(@AuthenticatedUser CurrentUser user, @Valid @RequestBody SettingsChange request) {
        return ai.save(user.userId(), request);
    }

    @PostMapping("/ai/rewrite")
    public Written rewrite(@AuthenticatedUser CurrentUser user, @Valid @RequestBody Rewrite request) {
        return ai.rewrite(user.userId(), request);
    }

    @PostMapping("/conversations/{chat}/ai/replies")
    public Suggestions replies(@AuthenticatedUser CurrentUser user, @PathVariable long chat,
                               @Valid @RequestBody Replies request) {
        return ai.replies(user.userId(), chat, request);
    }

    @PostMapping("/conversations/{chat}/ai/summary")
    public Summary summary(@AuthenticatedUser CurrentUser user, @PathVariable long chat,
                           @Valid @RequestBody Summarize request) {
        return ai.summary(user.userId(), chat, request);
    }

    @PostMapping("/conversations/{chat}/ai/ask")
    public Answer ask(@AuthenticatedUser CurrentUser user, @PathVariable long chat, @Valid @RequestBody Ask request) {
        return ai.ask(user.userId(), chat, request);
    }

    @PostMapping("/messages/{message}/ai/safety-check")
    public Safety safety(@AuthenticatedUser CurrentUser user, @PathVariable long message,
                         @Valid @RequestBody(required = false) SafetyRequest request) {
        return ai.safety(user.userId(), message, request == null ? new SafetyRequest(false, null) : request);
    }
}
