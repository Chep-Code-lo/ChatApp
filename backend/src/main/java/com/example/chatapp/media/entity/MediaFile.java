package com.example.chatapp.media.entity;

import java.time.LocalDateTime;
import java.time.ZoneOffset;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "files")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class MediaFile {

    public enum Kind { IMAGE, VIDEO, FILE, VOICE}

    public enum Status { PENDING, ATTACHED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "owner_id", nullable = false, updatable = false)
    private Long ownerId;

    @Enumerated(EnumType.STRING)
    @Column(name = "kind", nullable = false, updatable = false)
    private Kind kind;

    @Column(name = "original_name", nullable = false, length = 255)
    private String originalName;

    @Column(name = "mime_type", nullable = false, length = 127)
    private String mimeType;

    @Column(name = "size_bytes", nullable = false)
    private Long sizeBytes;

    @Column(name = "duration_ms")
    private Integer durationMs;

    @Column(name = "width")
    private Integer width;

    @Column(name = "height")
    private Integer height;

    @Column(name = "storage_key", nullable = false, length = 512)
    private String storageKey;

    @Column(name = "thumbnail_key", length = 512)
    private String thumbnailKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "attached_at")
    private LocalDateTime attachedAt;

    public static MediaFile pendingImage(Long ownerId, String originalName, String mimeType, long sizeBytes, int width, int height, String storageKey) {
        return pending(ownerId, Kind.IMAGE, originalName, mimeType, sizeBytes, width, height, null, storageKey);
    }

    public static MediaFile pending(long ownerId, Kind kind, String originalName, String mimeType,
                                    long sizeBytes, Integer width, Integer height, Integer durationMs,
                                    String storageKey) {
        MediaFile file = new MediaFile();

        file.ownerId = ownerId;
        file.kind = kind;
        file.durationMs = durationMs;
        file.originalName = originalName;
        file.mimeType = mimeType;
        file.sizeBytes = sizeBytes;
        file.width = width;
        file.height = height;
        file.storageKey = storageKey;
        file.status = Status.PENDING;

        return file;
    }
    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = LocalDateTime.now(ZoneOffset.UTC);
        }
    }
}
