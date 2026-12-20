package com.example.chatapp.translation.controller;

import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.security.AuthenticatedUser;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.translation.dto.TranslationDto.Language;
import com.example.chatapp.translation.dto.TranslationDto.Request;
import com.example.chatapp.translation.dto.TranslationDto.Translation;
import com.example.chatapp.translation.service.TranslationService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class TranslationController {
    private final TranslationService translations;

    @GetMapping("/translation/languages")
    public CursorPage<Language> languages(@RequestParam(required = false) String cursor,
                                          @RequestParam(defaultValue = "20") int limit) {
        return translations.languages(cursor, limit);
    }

    @GetMapping("/messages/{messageId}/translations")
    public Translation get(@AuthenticatedUser CurrentUser user, @PathVariable long messageId,
                           @RequestParam String targetLanguage) {
        return translations.get(user.userId(), messageId, targetLanguage);
    }

    @PostMapping("/messages/{messageId}/translations")
    public Translation translate(@AuthenticatedUser CurrentUser user, @PathVariable long messageId,
                                 @RequestBody Request request) {
        return translations.translate(user.userId(), messageId, request.targetLanguage());
    }
}
