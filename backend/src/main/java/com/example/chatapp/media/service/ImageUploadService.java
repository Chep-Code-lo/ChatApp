package com.example.chatapp.media.service;

import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.media.entity.MediaFile;
import com.example.chatapp.media.repository.MediaFileRepository;
import com.example.chatapp.media.storage.LocalFileStorage;
import com.example.chatapp.media.validation.ImageValidator;

import jakarta.transaction.Transactional;
import lombok.RequiredArgsConstructor;

@Service
@RequiredArgsConstructor
public class ImageUploadService {
    private final ImageValidator imageValidator;
    private final LocalFileStorage fileStorage;
    private final MediaFileRepository mediaFileRepository;

    // upload
    @Transactional
    public AttachmentDto upload(CurrentUser user, MultipartFile file) {
        var imageInfo = imageValidator.validate(file);

        String originalName = resolveOriginalName(
                file,
                imageInfo.mimeType());
        String storageKey = fileStorage.store(file);
        registerRollbackCleanup(storageKey);
        MediaFile mediaFile = MediaFile.pendingImage(
                user.userId(),
                originalName,
                imageInfo.mimeType(),
                file.getSize(),
                imageInfo.width(),
                imageInfo.height(),
                storageKey);
        MediaFile saved = mediaFileRepository.save(mediaFile);
        return new AttachmentDto(
                saved.getId().toString(),
                AttachmentDto.Kind.IMAGE,
                saved.getOriginalName(),
                saved.getMimeType(),
                saved.getSizeBytes(),
                null,
                saved.getWidth(),
                saved.getHeight(),
                saved.getThumbnailKey() != null);
    }
    private String resolveOriginalName(
            MultipartFile file, String mimeType) {
        String name = file.getOriginalFilename();
        String fallback = "image/png".equals(mimeType)
                ? "image.png"
                : "image.jpg";
        if (name == null || name.isBlank()) {
            return fallback;
        }
        name = name.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).strip();
        if (name.isBlank()
                || name.equals(".")
                || name.equals("..")
                || name.codePointCount(0, name.length()) > 255
                || name.codePoints().anyMatch(Character::isISOControl)) {
            return fallback;
        }
        return name;
    }
    private void registerRollbackCleanup(String storageKey) {
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status == STATUS_ROLLED_BACK) {
                            fileStorage.deleteIfExists(storageKey);
                        }

                    }
                });
    }
}
    