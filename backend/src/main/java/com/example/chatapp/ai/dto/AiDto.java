package com.example.chatapp.ai.dto;

import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;

public final class AiDto {
    private AiDto() {}

    public enum Mode {
        CORRECT_GRAMMAR, REWRITE, PROFESSIONAL, POLITE, FRIENDLY, SHORTEN, EXPAND, ADD_EMOJI, REMOVE_EMOJI
    }
    public enum Scope { UNREAD, LAST_N, TODAY, DATE_RANGE, RELATED_TO_ME }

    public record SettingsChange(@NotNull Boolean enabled, @NotNull Boolean shareContent,
                                 @NotBlank @Size(max = 35) String language, @NotNull @PositiveOrZero Long expectedRevision) {}
    public record Settings(boolean enabled, boolean shareContent, String language, long revision,
                           boolean available, List<String> languages, List<String> features) {}
    @com.fasterxml.jackson.annotation.JsonIgnoreProperties("targetLanguage") // Older clients sent AUTO for every edit.
    public record Rewrite(@NotBlank @Size(max = 4000) String text, @NotNull Mode mode,
                          Boolean refresh) {}
    public record Written(String result, Mode mode, boolean cached) {}
    public record Replies(@NotNull @Positive Long messageId, @Size(max = 35) String language, Boolean refresh) {}
    public record Suggestion(String text, String tone) {}
    public record Suggestions(List<Suggestion> suggestions, boolean cached) {}
    public record Summarize(Scope scope, @Min(1) @Max(10000) Integer limit, @Size(max = 35) String language,
                            Boolean refresh, @Size(max = 160) String unreadToken, Instant start, Instant end) {}
    public record Ask(@NotBlank @Size(max = 600) String question, @Size(max = 35) String language, Boolean refresh,
                      @Positive Long messageId) {
        public Ask(String question, String language, Boolean refresh) {
            this(question, language, refresh, null);
        }
    }
    public record Source(String messageId, String senderName, String snippet, Instant createdAt) {}
    public record Answer(String answer, String mode, List<Source> sources, boolean cached) {}
    public record Item(String text, List<String> messageIds, String assigneeUserId, String deadline) {}
    public record Summary(String conversationId, int messageCount, String overview, List<Item> keyPoints,
                          List<Item> decisions, List<Item> actionItems, List<Item> openQuestions, List<Item> mentions,
                          List<Item> topics, List<Source> sources, boolean cached, String generatedBy, boolean truncated) {}
    public record SafetyRequest(Boolean useAi, @Size(max = 35) String language) {}
    public record Safety(String riskLevel, List<String> signals, String explanation,
                         List<String> recommendations, String analysisMode) {}
}
