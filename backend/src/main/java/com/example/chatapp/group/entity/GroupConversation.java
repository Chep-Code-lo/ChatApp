package com.example.chatapp.group.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import org.hibernate.annotations.DynamicUpdate;

@DynamicUpdate
@Entity
@Table(name = "conversations")
public class GroupConversation {
    public enum Type { DIRECT, GROUP }
    public enum Status { ACTIVE, CLOSED }

    @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;
    @Enumerated(EnumType.STRING) @Column(nullable = false)
    private Type type;
    @Column(length = 100)
    private String title;
    @Column(name = "avatar_file_id")
    private Long avatarFileId;
    @Enumerated(EnumType.STRING) @Column(nullable = false)
    private Status status = Status.ACTIVE;
    @Column(name = "created_by", nullable = false)
    private Long createdBy;
    @Column(name = "created_at", insertable = false, updatable = false)
    private LocalDateTime createdAt;
    @Column(name = "updated_at", insertable = false, updatable = false)
    private LocalDateTime updatedAt;

    protected GroupConversation() { }
    public GroupConversation(String title, Long createdBy) {
        this.type = Type.GROUP;
        this.title = title;
        this.createdBy = createdBy;
    }
    public Long getId() { return id; }
    public String getTitle() { return title; }
    public void rename(String value) { this.title = value; }
    public Long getAvatarFileId() { return avatarFileId; }
    public void setAvatarFileId(Long value) { this.avatarFileId = value; }
    public void close() { status = Status.CLOSED; }
    public Status getStatus() { return status; }
    public Long getCreatedBy() { return createdBy; }
    public LocalDateTime getUpdatedAt() { return updatedAt; }
}
