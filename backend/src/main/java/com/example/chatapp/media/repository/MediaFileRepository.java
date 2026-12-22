package com.example.chatapp.media.repository;

import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import com.example.chatapp.media.entity.MediaFile;
public interface MediaFileRepository extends JpaRepository<MediaFile, Long> {
    @Query(value = """
            SELECT f.* FROM files f WHERE f.id = :id AND (
                (f.status = 'PENDING' AND f.owner_id = :user)
                OR (f.status = 'ATTACHED' AND (
                    EXISTS (SELECT 1 FROM users u
                        WHERE (u.avatar_file_id = f.id OR u.cover_file_id = f.id)
                        AND NOT EXISTS (SELECT 1 FROM user_blocks b
                            WHERE (b.blocker_id = u.id AND b.blocked_id = :user)
                               OR (b.blocker_id = :user AND b.blocked_id = u.id)))
                    OR EXISTS (SELECT 1 FROM conversations c JOIN conversation_members cm
                        ON cm.conversation_id = c.id WHERE c.avatar_file_id = f.id
                        AND cm.user_id = :user AND cm.left_at IS NULL)
                    OR EXISTS (SELECT 1 FROM message_attachments a JOIN conversation_members cm
                        ON cm.conversation_id = a.conversation_id WHERE a.file_id = f.id
                        AND cm.user_id = :user AND cm.left_at IS NULL))))
            """, nativeQuery = true)
    Optional<MediaFile> readable(long id, long user);

    @Query(value = "SELECT * FROM files WHERE id = :id AND owner_id = :user FOR UPDATE", nativeQuery = true)
    Optional<MediaFile> lockForDeletion(long id, long user);

    String UNUSED_IMAGE = """
            SELECT f.* FROM files f
            WHERE f.status='ATTACHED' AND f.kind='IMAGE'
              AND NOT EXISTS (SELECT 1 FROM users u WHERE u.avatar_file_id=f.id)
              AND NOT EXISTS (SELECT 1 FROM users u WHERE u.cover_file_id=f.id)
              AND NOT EXISTS (SELECT 1 FROM conversations c WHERE c.avatar_file_id=f.id)
              AND NOT EXISTS (SELECT 1 FROM message_attachments a WHERE a.file_id=f.id)
            """;

    @Query(value = UNUSED_IMAGE + " AND f.id=:id FOR UPDATE OF f", nativeQuery = true)
    Optional<MediaFile> lockUnusedImage(long id);

    @Query(value = UNUSED_IMAGE + " ORDER BY f.id LIMIT 100 FOR UPDATE OF f SKIP LOCKED", nativeQuery = true)
    List<MediaFile> unusedImages();

    // Wait for a deletion in progress before deciding whether its disk journal can be replayed.
    @Transactional
    @Query(value = "SELECT id FROM files WHERE id IN (:ids) ORDER BY id FOR UPDATE", nativeQuery = true)
    List<Long> lockRemainingIds(@Param("ids") List<Long> ids);

    @Query(value = """
            SELECT * FROM files WHERE status = 'PENDING'
                AND created_at < UTC_TIMESTAMP(3) - INTERVAL 24 HOUR
            ORDER BY created_at, id LIMIT 100 FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<MediaFile> expired();

    @Modifying
    @Transactional
    @Query(value = """
            UPDATE files SET thumbnail_key = :key WHERE id = :id AND storage_key = :original
                AND thumbnail_key IS NULL
            """, nativeQuery = true)
    int setThumbnail(long id, String original, String key);

    interface ThumbnailCandidate {
        Long getId();
        String getStorageKey();
        String getMimeType();
    }

    // Keep the scan bounded even if virtually every file already has a thumbnail.
    @Query(value = """
            SELECT id, mime_type AS mimeType,
                CASE WHEN kind IN ('IMAGE','VIDEO') AND thumbnail_key IS NULL
                    AND created_at < UTC_TIMESTAMP(3) - INTERVAL 2 MINUTE
                    AND (status='ATTACHED' OR created_at >= UTC_TIMESTAMP(3) - INTERVAL 24 HOUR)
                    THEN storage_key END AS storageKey
            FROM files WHERE id > :afterId ORDER BY id LIMIT 512
            """, nativeQuery = true)
    List<ThumbnailCandidate> thumbnailBatch(long afterId);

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
