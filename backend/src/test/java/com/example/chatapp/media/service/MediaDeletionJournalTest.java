package com.example.chatapp.media.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

import com.example.chatapp.config.StorageProperties;
import com.example.chatapp.media.entity.MediaFile;
import com.example.chatapp.media.repository.MediaFileRepository;
import com.example.chatapp.media.storage.LocalFileStorage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class MediaDeletionJournalTest {
    @TempDir Path root;
    private final MediaFileRepository files = mock(MediaFileRepository.class);
    private final MediaFile file = mock(MediaFile.class);
    private Path original, thumbnail;

    @BeforeEach void setup() throws IOException {
        original = Files.createFile(root.resolve("upload-1.bin"));
        thumbnail = Files.createFile(root.resolve("upload-2.bin"));
        when(file.getId()).thenReturn(5L);
        when(file.getStorageKey()).thenReturn("upload-1.bin");
        when(file.getThumbnailKey()).thenReturn("upload-2.bin");
    }

    private MediaDeletionJournal open() throws IOException {
        var properties = new StorageProperties(root);
        return new MediaDeletionJournal(files, new LocalFileStorage(properties), JsonMapper.builder().build(), properties);
    }

    @Test void restartAfterCommitDeletesBothFilesAndRemovesMarker() throws IOException {
        var ticket = open().prepare(List.of(file));
        assertThat(original).exists();
        open().recover();
        verify(files).lockRemainingIds(List.of(5L));
        assertThat(original).doesNotExist();
        assertThat(thumbnail).doesNotExist();
        assertThat(ticket.path()).doesNotExist();
    }

    @Test void rollbackProtectsOriginalAndThumbnail() throws IOException {
        var ticket = open().prepare(List.of(file));
        when(files.lockRemainingIds(List.of(5L))).thenReturn(List.of(5L));
        open().recover();
        assertThat(original).exists();
        assertThat(thumbnail).exists();
        assertThat(ticket.path()).doesNotExist();
    }

    @Test void failedUnlinkIsRetriedEvenIfOriginalIsAlreadyGone() throws IOException {
        var journal = open();
        var ticket = journal.prepare(List.of(file));
        Files.delete(thumbnail);
        Files.createDirectory(thumbnail);
        var blocker = Files.createFile(thumbnail.resolve("busy"));
        journal.committed(ticket);
        assertThat(original).doesNotExist();
        assertThat(ticket.path()).exists();
        Files.delete(blocker);
        open().recover();
        assertThat(ticket.path()).doesNotExist();
        assertThat(thumbnail).doesNotExist();
    }
}
