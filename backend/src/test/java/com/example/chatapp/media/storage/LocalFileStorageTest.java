package com.example.chatapp.media.storage;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockMultipartFile;

import com.example.chatapp.config.StorageProperties;

class LocalFileStorageTest {

    @TempDir
    Path root;

    @Test
    void deletesStoredFileAndAllowsRetry() throws IOException {
        var storage = new LocalFileStorage(
                new StorageProperties(root));

        var file = new MockMultipartFile(
                "file",
                new byte[] {1, 2, 3});

        String key = storage.store(file);

        assertTrue(Files.isRegularFile(root.resolve(key)));

        storage.deleteIfExists(key);

        assertFalse(Files.exists(root.resolve(key)));

        storage.deleteIfExists(key);
    }
    @Test
    void rejectsInvalidKeys() throws IOException {
        var storage = new LocalFileStorage(
                new StorageProperties(root));

        assertThrows(
                IllegalArgumentException.class,
                () -> storage.deleteIfExists("../upload-123.bin"));

        assertThrows(
                IllegalArgumentException.class,
                () -> storage.deleteIfExists("upload-123Xbin"));
    }
}