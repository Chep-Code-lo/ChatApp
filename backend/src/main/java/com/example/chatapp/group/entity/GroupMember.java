package com.example.chatapp.group.entity;

import jakarta.persistence.Column;
import jakarta.persistence.EmbeddedId;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.PostLoad;
import jakarta.persistence.PostPersist;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.hibernate.annotations.DynamicUpdate;
import org.springframework.data.domain.Persistable;

@DynamicUpdate
@Entity
@Table(name = "conversation_members")
public class GroupMember implements Persistable<GroupMemberId> {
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
    @Column(name = "unread_count", insertable = false, updatable = false) private int unreadCount;

    // Composite IDs are assigned before insertion. Avoid a merge/select per new member.
    @Transient private boolean newMember = true;
    @Override public GroupMemberId getId() { return id; }
    @Override public boolean isNew() { return newMember; }
    @PostLoad @PostPersist
    private void markPersisted() { newMember = false; }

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
    public void rejoin() {
        leftAt = null;
        leftReason = null;
        role = Role.MEMBER;
        joinedAt = LocalDateTime.now(ZoneOffset.UTC);
    }
    public void leave(LeftReason reason) {
        // Legacy rows may use the database clock, which can be ahead of this node.
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        leftAt = now.isBefore(joinedAt) ? joinedAt : now;
        leftReason = reason;
    }
}
