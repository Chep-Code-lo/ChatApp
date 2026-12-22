package com.example.chatapp.media.service;

import java.util.HashSet;
import java.util.List;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.media.repository.MediaFileRepository;
import com.example.chatapp.media.repository.MediaFileRepository.AttachmentRow;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class MediaAttachmentService {
    private final MediaFileRepository repository;
    private final MediaDeletionJournal deletions;

    /** Flush the new reference first. A shared file must survive until its last reference is gone. */
    public void releaseImage(Long id) {
        if (id == null) return;
        repository.flush();
        repository.lockUnusedImage(id).ifPresent(file -> {
            var ticket = deletions.prepare(List.of(file));
            repository.delete(file);
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override public void afterCommit() { deletions.committed(ticket); }
            });
        });
    }

    public long attachOwnedImage(long ownerId, long fileId) {
        var locked = lockForMessage(ownerId, AttachmentDto.Kind.IMAGE, List.of(fileId));
        markAttached(locked);
        return fileId;
    }

    @RequiredArgsConstructor(access = AccessLevel.PRIVATE)
    public static final class LockedFiles {
        private final long ownerId;
        private final AttachmentDto.Kind kind;
        private final List<Long> ids;
        private final List<AttachmentDto> attachments;
        public List<AttachmentDto> attachments() {
            return attachments;
        }
    }
    public LockedFiles lockForMessage(
            long ownerId,
            AttachmentDto.Kind kind,
            List<Long> fileIds) {

        if (kind == null
                || fileIds == null
                || fileIds.isEmpty()
                || fileIds.size() > 10
                || (kind == AttachmentDto.Kind.VOICE
                        && fileIds.size() != 1)
                || fileIds.stream().anyMatch(
                        id -> id == null || id <= 0)
                || new HashSet<>(fileIds).size() != fileIds.size()) {

            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "Danh sách tệp không hợp lệ.");
        }

        var ids = fileIds.stream()
                .sorted()
                .toList();

        var rows = repository.lockOwnedFiles(ownerId, ids);

        if (rows.size() != ids.size()) {
            throw new ApiException(
                    HttpStatus.NOT_FOUND,
                    kind == AttachmentDto.Kind.VOICE ? "VOICE_UPLOAD_MISSING" : "NOT_FOUND",
                    "Không tìm thấy tệp.");
        }

        if (rows.stream().anyMatch(
                row -> !kind.name().equals(row.getKind()))) {

            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "Loại tệp không khớp với loại tin nhắn.");
        }
        if (rows.stream().anyMatch(
                row -> !"PENDING".equals(row.getStatus()))) {
            throw conflict();
        }
        var byId = rows.stream()
                .collect(Collectors.toMap(
                        AttachmentRow::getId,
                        Function.identity()));
        var attachments = fileIds.stream()
                .map(id -> toDto(byId.get(id), kind))
                .toList();
        return new LockedFiles(
                ownerId,
                kind,
                ids,
                attachments);
    }
    public void markAttached(LockedFiles files) {
        int changed = repository.attachPending(
                files.ownerId,
                files.ids,
                files.kind.name());

        if (changed != files.ids.size()) {
            throw conflict();
        }
    }
    private static AttachmentDto toDto(
            AttachmentRow row,
            AttachmentDto.Kind kind) {

        Integer duration = row.getDurationMs();
        return new AttachmentDto(
                row.getId().toString(),
                kind,
                row.getOriginalName(),
                row.getMimeType(),
                row.getSizeBytes(),
                duration == null ? null : duration.longValue(),
                row.getWidth(),
                row.getHeight(),
                row.getThumbnailKey() != null);
    }
    private static ApiException conflict() {
        return new ApiException(
                HttpStatus.CONFLICT,
                "CONFLICT",
                "Tệp không còn ở trạng thái chờ.");
    }
}
