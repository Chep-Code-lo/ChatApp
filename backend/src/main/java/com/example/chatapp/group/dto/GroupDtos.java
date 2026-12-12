package com.example.chatapp.group.dto;

import com.example.chatapp.group.entity.GroupConversation.Status;
import com.example.chatapp.group.entity.GroupMember.Role;
import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.*;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

public final class GroupDtos {
    private GroupDtos() { }

    public record Create(@NotBlank @Size(max = 100) @JsonAlias("title") String name,
                         @NotNull @Size(min = 2, max = 255) List<@NotNull @Positive Long> memberIds,
                         @Positive Long avatarFileId) { }
    public record AddMembers(@NotNull @Size(min = 1, max = 255) @JsonAlias("memberIds")
                             List<@NotNull @Positive Long> userIds) { }
    public record Rename(@NotBlank @Size(max = 100) String name) { }
    public record Avatar(@NotNull @Positive Long fileId) { }
    public record ChangeRole(@NotNull Role role) { }
    public record Transfer(@NotNull @Positive Long newOwnerId) { }
    public record CreateInvite(@Min(1) @Max(168) Integer expiresInHours) {
        public int hours() { return expiresInHours == null ? 24 : expiresInHours; }
    }
    public record Join(@NotBlank @Size(max = 64) @JsonAlias("token") String inviteToken) { }
    public record SendMessage(@NotNull UUID clientMessageId, @NotBlank @Size(max = 4000) String text) { }
    public record ReadMessages(@NotNull @Positive Long messageId) { }
    public record Summary(long id, String title, Role role, int unreadCount, LocalDateTime updatedAt) { }
    public interface SummaryView {
        Long getId(); String getTitle(); Role getRole(); int getUnreadCount(); LocalDateTime getUpdatedAt();
        default Summary toDto() { return new Summary(getId(), getTitle(), getRole(), getUnreadCount(), getUpdatedAt()); }
    }
    public record Member(long userId, String displayName, Long avatarFileId, Role role, LocalDateTime joinedAt) { }
    public interface MemberView {
        Long getUserId(); String getDisplayName(); Long getAvatarFileId(); String getRole(); LocalDateTime getJoinedAt();
        default Member toDto() { return new Member(getUserId(), getDisplayName(), getAvatarFileId(), Role.valueOf(getRole()), getJoinedAt()); }
    }
    public record InviteSummary(long inviteId, LocalDateTime expiresAt, long createdBy) { }
    public record Detail(Summary group, List<Member> members, long conversationId, String name, Status status,
                         Long avatarFileId, List<InviteSummary> inviteLinks) { }
    public record Invite(long inviteId, String inviteToken, LocalDateTime expiresAt) { }
    public record LegacyInvite(long id, String token, LocalDateTime expiresAt) { }
    public record JoinResult(Detail detail, boolean created) { }
    public record Message(long id, long conversationId, long senderId, String clientMessageId,
                          String type, String originalText, LocalDateTime createdAt) { }
    public record SendResult(Message message, boolean created) { }
}
