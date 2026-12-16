package com.example.chatapp.media.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.example.chatapp.media.entity.MediaFile;
public interface MediaFileRepository extends JpaRepository<MediaFile, Long> {
    Optional<MediaFile> findByIdAndOwnerId(Long id, Long ownerId);
    interface AttachmentRow {
        Long getId();
        String getKind();
        String getStatus();
        String getOriginalName();
        String getMimeType();
        Long getSizeBytes();
        Integer getDurationMs();
        Integer getWidth();
        Integer getHeight();
        String getThumbnailKey();
    }
    @Query(value = """
            SELECT id, kind, status, original_name AS originalName,
                   mime_type AS mimeType, size_bytes AS sizeBytes,
                   duration_ms AS durationMs, width, height,
                   thumbnail_key AS thumbnailKey
            FROM files
            WHERE owner_id = :ownerId
              AND id IN (:ids)
            ORDER BY id
            FOR UPDATE
            """, nativeQuery = true)
    List<AttachmentRow> lockOwnedFiles(
            @Param("ownerId") long ownerId,
            @Param("ids") List<Long> ids);
    @Modifying
    @Query(value = """
            UPDATE files
            SET status = 'ATTACHED',
                attached_at = UTC_TIMESTAMP(3)
            WHERE owner_id = :ownerId
              AND id IN (:ids)
              AND kind = :kind
              AND status = 'PENDING'
            """, nativeQuery = true)
    int attachPending(
            @Param("ownerId") long ownerId,
            @Param("ids") List<Long> ids,
            @Param("kind") String kind);
}