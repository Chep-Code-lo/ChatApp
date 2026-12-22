package com.example.chatapp.media.service;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.config.StorageProperties;
import com.example.chatapp.media.entity.MediaFile;
import com.example.chatapp.media.repository.MediaFileRepository;
import com.example.chatapp.media.storage.LocalFileStorage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
@Slf4j
public class MediaDeletionJournal {
    record Entry(long id, String original, String thumbnail) {}
    record Ticket(Path path, List<Entry> entries) {}
    private final MediaFileRepository files;
    private final LocalFileStorage storage;
    private final JsonMapper json;
    private final Path directory;

    public MediaDeletionJournal(MediaFileRepository files, LocalFileStorage storage, JsonMapper json,
                                StorageProperties properties) throws IOException {
        this.files = files;
        this.storage = storage;
        this.json = json;
        directory = Files.createDirectories(properties.root().resolve(".deletes"));
    }

    // Called while the file rows are locked. Never commit a deletion without its recovery record.
    Ticket prepare(List<MediaFile> batch) {
        var entries = batch.stream().map(f -> new Entry(f.getId(), f.getStorageKey(), f.getThumbnailKey())).toList();
        String id = UUID.randomUUID().toString();
        var path = directory.resolve(id + ".json");
        var temp = directory.resolve(id + ".tmp");
        try {
            Files.write(temp, json.writeValueAsBytes(entries));
            Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE);
            return new Ticket(path, entries);
        } catch (IOException | JacksonException failure) {
            log.error("Media deletion journal unavailable ({})", failure.getClass().getSimpleName());
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "FILE_STORAGE_ERROR", "Không thể ghi tác vụ xóa tệp.");
        }
    }

    void committed(Ticket ticket) {
        remove(ticket, Set.of());
    }

    @Scheduled(fixedDelayString = "${app.storage.delete-retry-ms:60000}", initialDelay = 10000)
    public void recover() throws IOException {
        try (var markers = Files.newDirectoryStream(directory, "*.json")) {
            int count = 0;
            for (var path : markers) {
                if (++count > 100) break;
                try {
                    var entries = List.of(json.readValue(Files.readAllBytes(path), Entry[].class));
                    if (entries.isEmpty()) continue;
                    // A crash before commit or a rollback leaves live rows. Never unlink their files.
                    var existing = files.lockRemainingIds(entries.stream().map(Entry::id).toList());
                    remove(new Ticket(path, entries), new HashSet<>(existing));
                } catch (NoSuchFileException completed) {
                    // Normal cleanup won the race.
                } catch (JacksonException | IOException | IllegalArgumentException invalid) {
                    log.warn("Cannot replay media deletion {} ({})", path.getFileName(), invalid.getClass().getSimpleName());
                }
            }
        }
    }

    private void remove(Ticket ticket, Set<Long> existing) {
        boolean complete = true;
        for (var entry : ticket.entries()) {
            if (existing.contains(entry.id())) continue;
            try {
                storage.deleteNow(entry.original());
                storage.deleteNow(entry.thumbnail());
            } catch (IOException | IllegalArgumentException failure) {
                complete = false;
                log.warn("Media deletion deferred for file {}", entry.id());
            }
        }
        if (complete) {
            try {
                Files.deleteIfExists(ticket.path());
            } catch (IOException failure) {
                log.warn("Media deletion journal cleanup deferred");
            }
        }
    }
}
