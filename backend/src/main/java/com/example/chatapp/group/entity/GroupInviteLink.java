package com.example.chatapp.group.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;

@Entity @Table(name = "group_invite_links")
public class GroupInviteLink {
    @Id @GeneratedValue(strategy = GenerationType.IDENTITY) private Long id;
    @Column(name = "conversation_id", nullable = false) private Long conversationId;
    @Column(name = "token_hash", nullable = false, length = 64) private String tokenHash;
    @Column(name = "created_by", nullable = false) private Long createdBy;
    @Column(name = "expires_at", nullable = false) private LocalDateTime expiresAt;
    @Column(name = "revoked_at") private LocalDateTime revokedAt;
    @Column(name = "created_at", nullable = false, updatable = false) private LocalDateTime createdAt;
    protected GroupInviteLink() { }
    public GroupInviteLink(Long conversationId, String tokenHash, Long createdBy,
                           LocalDateTime createdAt, LocalDateTime expiresAt) {
        this.conversationId = conversationId;
        this.tokenHash = tokenHash;
        this.createdBy = createdBy;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
    }
    public Long getId() { return id; }
    public Long getConversationId() { return conversationId; }
    public Long getCreatedBy() { return createdBy; }
    public LocalDateTime getExpiresAt() { return expiresAt; }
    public boolean active(LocalDateTime now) { return revokedAt == null && expiresAt.isAfter(now); }
    public void revoke() { revokedAt = LocalDateTime.now(java.time.ZoneOffset.UTC); }
}
