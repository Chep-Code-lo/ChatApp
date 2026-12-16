package com.example.chatapp.chat;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

final class VoiceTransfer {
    // Limits of the current DIRECT endpoint.
    static final int MAX_BYTES = 5 * 1024 * 1024;
    static final int MAX_DURATION_MS = 300_000;

    private VoiceTransfer() {}

    static void copy(InputStream input, OutputStream output, long expected) throws IOException {
        if (expected == 0 || expected > MAX_BYTES) {
            throw new IOException("Invalid voice size");
        }
        byte[] buffer = new byte[8192];
        int total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > MAX_BYTES) {
                throw new IOException("Voice download exceeds limit");
            }
            output.write(buffer, 0, count);
        }
        if (total == 0 || (expected >= 0 && total != expected)) {
            throw new IOException("Incomplete voice download");
        }
    }
}
