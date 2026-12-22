package com.example.chatapp.chat.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.LocalDateTime;
import java.util.UUID;

public final class DirectChatDto {
    private DirectChatDto() {}

    public record Person(long userId, String displayName, Long avatarFileId) {}
    public record Voice(long attachmentId, int durationMs, long sizeBytes, String mimeType, String fileId) {}
    public record Message(long messageId, long conversationId, Person sender, String clientMessageId,
                          String type, String originalText, LocalDateTime createdAt, Voice voice,
                          @com.fasterxml.jackson.annotation.JsonIgnore Long replyId,
                          @com.fasterxml.jackson.annotation.JsonIgnore boolean forwarded) {
        public Message(long messageId, long conversationId, Person sender, String clientMessageId,
                       String type, String originalText, LocalDateTime createdAt, Voice voice) {
            this(messageId, conversationId, sender, clientMessageId, type, originalText, createdAt, voice, null, false);
        }
    }
    public record Conversation(long conversationId, Person peer, Message lastMessage,
                               long unreadCount, Long peerLastReadMessageId, LocalDateTime updatedAt) {}
    public record Open(@Positive long peerId) {}
    public record Send(@NotNull UUID clientMessageId, @NotBlank @Size(max = 4000) String originalText) {}
    public record Read(@Positive long messageId) {}
}
