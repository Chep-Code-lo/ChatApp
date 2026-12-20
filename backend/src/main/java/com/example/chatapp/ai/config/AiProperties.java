package com.example.chatapp.ai.config;

import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Pattern;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "app.ai")
public record AiProperties(
        boolean enabled,
        String baseUrl,
        String apiKey,
        String model,
        String fallbackModel,
        ApiMode apiMode,
        JsonMode jsonMode,
        @DecimalMin("0") @DecimalMax("2") Double temperature,
        TokenParam completionTokenParam,
        @Min(100) @Max(30000) int connectTimeoutMs,
        @Min(100) @Max(120000) int requestTimeoutMs,
        @Min(1) @Max(64) int maxConcurrentRequests,
        @Min(0) @Max(256) int maxQueueSize,
        @Min(128) @Max(128000) int maxInputTokens,
        @Min(16) @Max(16384) int maxOutputTokens,
        boolean summaryEnabled,
        boolean ragEnabled,
        boolean writingEnabled,
        boolean smartReplyEnabled,
        boolean translationEnabled,
        boolean safetyEnabled,
        boolean cacheEnabled,
        @Min(1) @Max(10000) int cacheMaxEntries,
        @Min(1) @Max(3600) int cacheTtlSeconds,
        @Min(1) @Max(1000) int rateLimitPerMinute,
        @Min(1) @Max(100000) int rateLimitPerDay,
        @Min(1) long dailyTokenBudget,
        @Min(1) @Max(200) int summaryMaxMessages,
        @Min(1) @Max(30) int ragTopK,
        @Min(1) @Max(10) int smartReplyContextMessages,
        @Min(1) @Max(12) int translationContextMessages,
        @NotEmpty List<@Pattern(regexp = "[a-zA-Z]{2,8}(-[a-zA-Z0-9]{1,8})*") String> languages) {

    public enum ApiMode { CHAT_COMPLETIONS, RESPONSES }
    public enum JsonMode { JSON_OBJECT, TEXT }
    public enum TokenParam { MAX_COMPLETION_TOKENS, MAX_TOKENS }

    public boolean enabled(String feature) {
        return enabled && switch (feature) {
            case "SUMMARY" -> summaryEnabled;
            case "RAG" -> ragEnabled;
            case "WRITING" -> writingEnabled;
            case "SMART_REPLY" -> smartReplyEnabled;
            case "TRANSLATION" -> translationEnabled;
            case "SAFETY" -> safetyEnabled;
            default -> false;
        };
    }

    @Override
    public String toString() {
        return "AiProperties[enabled=" + enabled + ", apiMode=" + apiMode + "]";
    }
}
