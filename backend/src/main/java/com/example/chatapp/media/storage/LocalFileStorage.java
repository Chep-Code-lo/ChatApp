package com.example.chatapp.media.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.config.StorageProperties;

import lombok.extern.slf4j.Slf4j;

@Slf4j
@Service
public class LocalFileStorage {
    private static final Pattern STORAGE_KEY = Pattern.compile("upload-[a-zA-Z0-9_-]+[.]bin");
    private final Path root;
    private final ArrayBlockingQueue<String> retries = new ArrayBlockingQueue<>(2048);

    public LocalFileStorage(StorageProperties properties) throws IOException {
        this.root = properties.root().toAbsolutePath().normalize();
        Files.createDirectories(root);
    }

    public String store(MultipartFile file) {
        if (file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "File tải lên không được rỗng");
        }
        Path destination = null;
        try {
            destination = Files.createTempFile(root, "upload-", ".bin");
            try (InputStream input = file.getInputStream()) {
                Files.copy(input, destination, StandardCopyOption.REPLACE_EXISTING);
            }
            return destination.getFileName().toString();
        } catch (IOException | RuntimeException exception) {
            if (destination != null) deleteIfExists(destination.getFileName().toString());
            log.error("Không thể lưu file upload", exception);
            throw new ApiException(HttpStatus.INTERNAL_SERVER_ERROR, "FILE_STORAGE_ERROR",
                    "Không thể lưu file. Vui lòng thử lại sau.");
        }
    }

    public Path resolve(String key) {
        if (key == null || !STORAGE_KEY.matcher(key).matches() || Files.isSymbolicLink(root.resolve(key))) {
            throw new IllegalArgumentException("Storage key không hợp lệ");
        }
        return root.resolve(key);
    }

    public Path reserveThumbnail() throws IOException {
        return Files.createTempFile(root, "upload-", ".bin");
    }

    public void deleteIfExists(String storageKey) {
        if (storageKey == null || storageKey.isBlank()) {
            return;
        }
        if (!STORAGE_KEY.matcher(storageKey).matches()) {
            throw new IllegalArgumentException(
                    "Storage key không hợp lệ");
        }
        Path target = root.resolve(storageKey).normalize();
        if (!target.startsWith(root)) {
            throw new IllegalArgumentException(
                    "Đường dẫn không hợp lệ");
        }
        try {
            Files.deleteIfExists(target);
        } catch (IOException exception) {
            if (!retries.offer(storageKey)) log.error("Storage retry queue full");
            log.error("Không thể xóa file: {}", storageKey, exception);
        }
    }

    @Scheduled(fixedDelay = 60000)
    public void retryDeletes() {
        int count = Math.min(100, retries.size());
        for (int i = 0; i < count; i++) deleteIfExists(retries.poll());
    }
}
