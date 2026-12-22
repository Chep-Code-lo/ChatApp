package com.example.chatapp.common.push;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties("app.push")
public record PushProperties(
        @DefaultValue("3000") @Min(1) @Max(120000) int connectTimeoutMs,
        @DefaultValue("4000") @Min(1) @Max(120000) int requestTimeoutMs,
        @DefaultValue("5000") @Min(1) @Max(120000) int oauthTimeoutMs,
        @DefaultValue("4") @Min(1) @Max(64) int senderThreads,
        @DefaultValue("4") @Min(1) @Max(64) int callSenderThreads,
        @DefaultValue("64") @Min(1) @Max(10000) int senderQueueSize,
        @DefaultValue("2") @Min(1) @Max(32) int dispatchThreads,
        @DefaultValue("128") @Min(1) @Max(10000) int dispatchQueueSize,
        @DefaultValue("4096") @Min(1) @Max(100000) int maxPending,
        @DefaultValue("4") @Min(1) @Max(10) int maxAttempts) {}
