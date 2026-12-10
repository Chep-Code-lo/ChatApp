package com.example.chatapp.group.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Entity @Table(name = "conversation_members")
public class GroupMember {
    public enum Role { OWNER, ADMIN, MEMBER }
    public enum LeftReason { LEFT, REMOVED }

    @EmbeddedId
    private GroupMemberId id;
    @Enumerated(EnumType.STRING) @Column(nullable = false)
    private Role role = Role.MEMBER;
    @Column(name = "joined_at", nullable = false)
    private LocalDateTime joinedAt;
    @Column(name = "left_at") private LocalDateTime leftAt;
    @Enumerated(EnumType.STRING) @Column(name = "left_reason") private LeftReason leftReason;
    @Column(name = "last_read_message_id") private Long lastReadMessageId;
    @Column(name = "unread_count", nullable = false) private int unreadCount;

    protected GroupMember() { }
    public GroupMember(Long conversationId, Long userId, Role role) {
        this.id = new GroupMemberId(conversationId, userId);
        this.role = role;
        this.joinedAt = LocalDateTime.now(ZoneOffset.UTC);
    }
    public Long getConversationId() { return id.conversationId(); }
    public Long getUserId() { return id.userId(); }
    public Role getRole() { return role; }
    public void setRole(Role role) { this.role = role; }
    public LocalDateTime getJoinedAt() { return joinedAt; }
    public boolean isActive() { return leftAt == null; }
    public boolean wasRemoved() { return leftReason == LeftReason.REMOVED; }
    public void rejoin() { leftAt = null; leftReason = null; role = Role.MEMBER; unreadCount = 0; lastReadMessageId = null; joinedAt = LocalDateTime.now(ZoneOffset.UTC); }
    public void leave(LeftReason reason) { leftAt = LocalDateTime.now(java.time.ZoneOffset.UTC); leftReason = reason; }
    public void markRead(Long messageId, int unreadCount) { lastReadMessageId = messageId; this.unreadCount = unreadCount; }
}
