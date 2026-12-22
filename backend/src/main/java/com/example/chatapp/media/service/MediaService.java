package com.example.chatapp.media.service;

import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.media.entity.MediaFile;
import com.example.chatapp.media.repository.MediaFileRepository;
import com.example.chatapp.media.storage.LocalFileStorage;
import com.example.chatapp.media.validation.MediaInspector;
import com.example.chatapp.media.validation.MediaSizeValidator;
import com.example.chatapp.media.validation.MediaTools;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
@Slf4j
@RequiredArgsConstructor
public class MediaService {
    private final LocalFileStorage storage;
    private final MediaDeletionJournal deletions;
    private final StorageQuota quota;
    private final MediaInspector inspector;
    private final MediaTools tools;
    private final MediaFileRepository files;
    private final TransactionTemplate transactions;
    private final Set<Long> queued = ConcurrentHashMap.newKeySet();
    private long thumbnailCursor;
    private final ThreadPoolExecutor thumbnails = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), Thread.ofPlatform().name("thumbnail-", 0).factory());

    @Transactional(propagation = Propagation.NEVER)
    public AttachmentDto upload(long user, MultipartFile file, MediaFile.Kind kind, Long durationMs) {
        MediaSizeValidator.validateMaxSize(kind == null ? MediaFile.Kind.VIDEO : kind, file.getSize());
        String originalName = name(file.getOriginalFilename());
        quota.check(user, file.getSize());
        String key = storage.store(file);
        boolean persisted = false;
        try {
            var path = storage.resolve(key);
            var metadata = inspector.inspect(path, kind, durationMs);
            MediaFile pending = MediaFile.pending(user, metadata.kind(), originalName, metadata.mime(),
                    Files.size(path), metadata.width(), metadata.height(), metadata.duration(), key);
            MediaFile saved = transactions.execute(tx -> {
                quota.lockAndCheck(user, pending.getSizeBytes());
                return files.saveAndFlush(pending);
            });
            persisted = true;
            if (metadata.width() != null && !enqueue(saved.getId(), key, metadata.format())) {
                log.warn("Thumbnail deferred for file {}", saved.getId());
            }
            return dto(saved);
        } catch (IOException e) {
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "FILE_STORAGE_ERROR", "Không thể đọc tệp.");
        } finally {
            if (!persisted) storage.deleteIfExists(key);
        }
    }

    private boolean enqueue(long id, String original, String format) {
        if (!queued.add(id)) return true;
        try {
            thumbnails.execute(() -> {
                try {
                    thumbnail(id, original, format);
                } finally {
                    queued.remove(id);
                }
            });
            return true;
        } catch (RejectedExecutionException busy) {
            queued.remove(id);
            return false;
        }
    }

    @Scheduled(initialDelay = 120_000, fixedDelay = 300_000)
    public synchronized void recoverThumbnails() {
        if (thumbnails.getQueue().remainingCapacity() < 32) return;
        var batch = files.thumbnailBatch(thumbnailCursor);
        int jobs = 0;
        for (var row : batch) {
            if (row.getStorageKey() != null) {
                String format = switch (row.getMimeType()) {
                    case "image/jpeg" -> "jpeg_pipe";
                    case "image/png" -> "png_pipe";
                    case "image/webp" -> "webp_pipe";
                    case "video/mp4" -> "mov";
                    default -> null;
                };
                if (format != null) {
                    if (!enqueue(row.getId(), row.getStorageKey(), format)) return;
                    jobs++;
                }
            }
            thumbnailCursor = row.getId();
            if (jobs == 16) return;
        }
        if (batch.size() < 512) thumbnailCursor = 0;
    }

    private void thumbnail(long id, String original, String format) {
        String key = null;
        try {
            var destination = storage.reserveThumbnail();
            key = destination.getFileName().toString();
            tools.thumbnail(storage.resolve(original), format, destination);
            if (Files.size(destination) > 0 && files.setThumbnail(id, original, key) == 1) key = null;
        } catch (RuntimeException | IOException e) {
            log.warn("Thumbnail failed for file {}", id);
        } finally {
            if (key != null) storage.deleteIfExists(key);
        }
    }

    public MediaFile readable(long user, long id) {
        return files.readable(id, user).orElseThrow(MediaService::notFound);
    }

    @Transactional(propagation = Propagation.NEVER)
    public void delete(long user, long id) {
        var deleted = transactions.execute(status -> {
            MediaFile file = files.lockForDeletion(id, user).orElseThrow(MediaService::notFound);
            if (file.getStatus() != MediaFile.Status.PENDING) {
                throw new ApiException(HttpStatus.CONFLICT, "CONFLICT", "Tệp đã được sử dụng.");
            }
            var ticket = deletions.prepare(java.util.List.of(file));
            files.delete(file);
            return ticket;
        });
        deletions.committed(deleted);
    }

    @Scheduled(fixedDelay = 3600000, initialDelay = 60000)
    public void cleanExpired() {
        cleanBatch(files::expired);
        // Recover images detached before reference-aware deletion was introduced.
        cleanBatch(files::unusedImages);
    }

    private void cleanBatch(java.util.function.Supplier<java.util.List<MediaFile>> candidates) {
        for (int i = 0; i < 100; i++) {
            var deleted = transactions.execute(status -> {
                var batch = candidates.get();
                if (batch.isEmpty()) return null;
                var ticket = deletions.prepare(batch);
                files.deleteAllInBatch(batch);
                return ticket;
            });
            if (deleted == null) break;
            deletions.committed(deleted);
            if (deleted.entries().size() < 100) break;
        }
    }

    private static String name(String supplied) {
        if (supplied == null || supplied.isBlank()) return "upload";
        String base = supplied.replace('\\', '/');
        base = base.substring(base.lastIndexOf('/') + 1).strip();
        if (base.isBlank() || base.equals(".") || base.equals("..") || base.codePointCount(0, base.length()) > 255
                || base.codePoints().anyMatch(Character::isISOControl)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Tên tệp không hợp lệ.");
        }
        return base;
    }

    public static AttachmentDto dto(MediaFile file) {
        return new AttachmentDto(file.getId().toString(), AttachmentDto.Kind.valueOf(file.getKind().name()),
                file.getOriginalName(), file.getMimeType(), file.getSizeBytes(),
                file.getDurationMs() == null ? null : file.getDurationMs().longValue(),
                file.getWidth(), file.getHeight(), file.getThumbnailKey() != null);
    }

    public static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy tệp.");
    }

    @PreDestroy
    void stop() {
        thumbnails.shutdownNow();
    }
}
