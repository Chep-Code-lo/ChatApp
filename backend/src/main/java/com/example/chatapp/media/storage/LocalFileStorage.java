package com.example.chatapp.media.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.util.unit.DataSize;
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
    @Value("${app.storage.min-free:2GB}")
    private DataSize minFree = DataSize.ofGigabytes(2);
    private long inFlight;
    private final Path retries;

    public LocalFileStorage(StorageProperties properties) throws IOException {
        this.root = properties.root().toAbsolutePath().normalize();
        retries = Files.createDirectories(root.resolve(".retry"));
    }

    public String store(MultipartFile file) {
        if (file.isEmpty()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "File tải lên không được rỗng");
        }
        reserveSpace(file.getSize());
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
        } finally {
            releaseSpace(file.getSize());
        }
    }

    private synchronized void reserveSpace(long size) {
        try {
            if (minFree.toBytes() < 0 || Files.getFileStore(root).getUsableSpace() - inFlight - size < minFree.toBytes())
                throw new ApiException(HttpStatus.INSUFFICIENT_STORAGE, "STORAGE_FULL", "Máy chủ sắp hết dung lượng.");
            inFlight += size;
        } catch (IOException unavailable) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "FILE_STORAGE_ERROR", "Không thể kiểm tra dung lượng.");
        }
    }

    private synchronized void releaseSpace(long size) { inFlight -= size; }

    public Path resolve(String key) {
        if (key == null || !STORAGE_KEY.matcher(key).matches() || Files.isSymbolicLink(root.resolve(key))) {
            throw new IllegalArgumentException("Storage key không hợp lệ");
        }
        return root.resolve(key);
    }

    public Path reserveThumbnail() throws IOException {
        reserveSpace(0);
        return Files.createTempFile(root, "upload-", ".bin");
    }

    public void deleteIfExists(String key) {
        try {
            deleteNow(key);
        } catch (IOException failed) {
            // Temporary uploads have no database row. Keep a durable marker if immediate cleanup fails.
            try {
                Files.write(retries.resolve(key), new byte[0], java.nio.file.StandardOpenOption.CREATE,
                        java.nio.file.StandardOpenOption.WRITE, java.nio.file.LinkOption.NOFOLLOW_LINKS);
            } catch (IOException unavailable) {
                log.error("Could not record temporary file cleanup ({})", unavailable.getClass().getSimpleName());
            }
        }
    }

    public void deleteNow(String key) throws IOException {
        if (key == null || key.isBlank()) return;
        if (!STORAGE_KEY.matcher(key).matches()) throw new IllegalArgumentException("Invalid storage key");
        Files.deleteIfExists(root.resolve(key));
    }

    @Scheduled(fixedDelayString = "${app.storage.delete-retry-ms:60000}")
    public void retryDeletes() throws IOException {
        try (var markers = Files.newDirectoryStream(retries, "upload-*.bin")) {
            int count = 0;
            for (Path marker : markers) {
                if (++count > 100) break;
                try {
                    deleteNow(marker.getFileName().toString());
                    Files.deleteIfExists(marker);
                } catch (IOException | IllegalArgumentException failed) {
                    log.warn("Temporary file cleanup deferred ({})", failed.getClass().getSimpleName());
                }
            }
        }
    }
}
