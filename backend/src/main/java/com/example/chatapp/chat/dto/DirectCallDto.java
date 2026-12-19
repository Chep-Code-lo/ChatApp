package com.example.chatapp.chat.dto;

import java.time.LocalDateTime;
import java.util.UUID;
import jakarta.validation.constraints.NotNull;

public final class DirectCallDto {
    private DirectCallDto() {}
    public enum Action { ACCEPT, REJECT, CANCEL, CONNECTED, FAILED, END }
    public record Start(@NotNull UUID clientCallId) {}
    public record Update(@NotNull Action action) {}
    public record Call(long callId, long callerId, long calleeId, String status, String endReason,
                       LocalDateTime createdAt, LocalDateTime connectedAt, LocalDateTime endedAt,
                       long durationSeconds) {}
    public record Signal(long callId, String kind, String payload) {}
}
