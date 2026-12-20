package com.example.chatapp.group.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.time.Instant;

public final class ContactDtos {
    private ContactDtos() { }

    public enum Relationship { NONE, FRIEND, REQUEST_SENT, REQUEST_RECEIVED }
    public enum Status { PENDING, ACCEPTED, REJECTED, CANCELLED }
    public record SendRequest(@NotNull @Positive Long receiverId) { }
    public record Person(long userId, String displayName, Long avatarFileId) { }
    public record Contact(long userId, String displayName, Long avatarFileId, Relationship relationship) { }
    public record Activity(long requestId, long senderId, long receiverId, Status status, Instant createdAt,
                           Instant occurredAt, Person otherUser) { }
    public record Request(long requestId, long senderId, long receiverId, Status status, Instant createdAt) { }
}
