package com.example.chatapp.translation.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;

public final class TranslationDto {
    private TranslationDto() {}

    public record Language(String code, String displayName) {}

    public record Request(String targetLanguage) {
        @JsonAnySetter
        public void rejectUnknownField(String key, Object value) {
            throw new IllegalArgumentException("Chỉ nhận ngôn ngữ đích.");
        }
    }

    public record Translation(String messageId, String targetLanguage, String sourceLanguage,
                              String translatedText) {}
}
