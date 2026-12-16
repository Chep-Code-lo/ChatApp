package com.example.chatapp.chat.dto;

import java.time.Instant;

public final class ConversationDto {
    private ConversationDto() {}

    public record Direct(Long userId) {}

    public record Summary(String conversationId, String type, String name, String avatarFileId,
                          ChatMessageDto.Message lastMessage, long unreadCount, Instant updatedAt) {}

    public record Opened(Summary conversation, boolean created) {}
}
