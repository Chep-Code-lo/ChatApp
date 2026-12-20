package com.example.chatapp.translation.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonInclude;

public final class TranslationDto {
    private TranslationDto() {}

    public record Language(String code, String displayName) {}

    public enum Mode { STANDARD, AI, AUTO }

    public record Request(String targetLanguage, Mode mode, Boolean allowStandardFallback, Boolean refresh) {
        public Request {
            allowStandardFallback = Boolean.TRUE.equals(allowStandardFallback);
            refresh = Boolean.TRUE.equals(refresh);
        }
        public Request(String targetLanguage) { this(targetLanguage, Mode.STANDARD, false, false); }
        @JsonAnySetter
        public void rejectUnknownField(String key, Object value) {
            throw new IllegalArgumentException("Trường dịch không hợp lệ.");
        }
    }

    public record Translation(String messageId, String targetLanguage, String sourceLanguage,
                              String translatedText, @JsonInclude(JsonInclude.Include.NON_NULL) String mode,
                              @JsonInclude(JsonInclude.Include.NON_NULL) Boolean cached) {
        public Translation(String id, String target, String source, String text) {
            this(id, target, source, text, null, null);
        }
    }
}
