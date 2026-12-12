package com.example.chatapp.group.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.LocalDateTime;
import org.hibernate.annotations.DynamicUpdate;

/** Maps only the file metadata needed to attach an existing upload; never creates files. */
@Entity @Table(name = "files") @DynamicUpdate
public class GroupAvatarFile {
    public enum Kind { IMAGE, VIDEO, FILE, VOICE }
    public enum Status { PENDING, ATTACHED }
    @Id private Long id;
    @Column(name = "owner_id", nullable = false) private Long ownerId;
    @Enumerated(EnumType.STRING) private Kind kind;
    @Enumerated(EnumType.STRING) private Status status;
    @Column(name = "created_at", insertable = false, updatable = false) private LocalDateTime createdAt;
    @Column(name = "attached_at") private LocalDateTime attachedAt;
    protected GroupAvatarFile() { }
    public Long getOwnerId() { return ownerId; }
    public Kind getKind() { return kind; }
    public Status getStatus() { return status; }
    public LocalDateTime getCreatedAt() { return createdAt; }
    public void attach(LocalDateTime now) { status = Status.ATTACHED; attachedAt = now; }
}
