package com.example.chatapp.group.dto;

import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.group.dto.ContactDtos.Person;
import com.example.chatapp.group.entity.GroupConversation.Status;
import com.example.chatapp.group.entity.GroupMember.LeftReason;
import com.example.chatapp.group.entity.GroupMember.Role;
import java.time.Instant;
import java.util.Set;

public final class GroupEventDtos {
    private GroupEventDtos() { }

    public record RequestCreated(long requestId, Person sender, Instant createdAt) { }
    public record RequestUpdated(long requestId, ContactDtos.Status status, Person otherUser) { }
    public record FriendRemoved(long userId) { }
    public record GroupUpdated(long conversationId, String name, Long avatarFileId, Status status) { }
    public record Member(long userId, String displayName, Long avatarFileId, Role role) { }
    public record MemberAdded(long conversationId, Member member, long addedBy) { }
    public record MemberRemoved(long conversationId, long userId, LeftReason reason) { }
    public record RoleUpdated(long conversationId, long userId, Role role) { }

    /** Internal delivery instruction. Only event is serialized to /ws. */
    public record Delivery(Set<Long> recipients, RealtimeEvent<?> event) {
        public Delivery { recipients = Set.copyOf(recipients); }
    }

    /** Chat builds its user-specific conversation.updated for these new members. */
    public record ConversationJoined(long conversationId, Set<Long> userIds) {
        public ConversationJoined { userIds = Set.copyOf(userIds); }
    }
}
