package com.example.chatapp.media;

import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.util.function.BooleanSupplier;

/** Verifies a complete binary response before the caller opens the local preview. */
final class MediaTransfer {
    private static final long MIB = 1024L * 1024;

    private MediaTransfer() {}

    static long limit(MediaGalleryState.Kind kind, boolean thumbnail) {
        if (thumbnail) return MIB;
        switch (kind) {
            case IMAGE:
            case VOICE: return 10 * MIB;
            case VIDEO: return 50 * MIB;
            case FILE: return 25 * MIB;
            default: throw new IllegalArgumentException("Unsupported media kind");
        }
    }

    static long validate(int status, String contentRange, long contentLength,
                         long expectedBytes, long maxBytes) throws IOException {
        checkSize(expectedBytes, maxBytes);
        checkSize(contentLength, maxBytes);
        if (expectedBytes > 0 && contentLength > 0 && contentLength != expectedBytes) {
            throw new IOException("Attachment size changed");
        }
        if (status == 200 && contentRange == null) {
            return contentLength == -1 ? expectedBytes : contentLength;
        }
        // A response to bytes=0- must cover the entire resource, including its last byte.
        if (status == 206 && contentLength > 0
                && ("bytes 0-" + (contentLength - 1) + "/" + contentLength).equalsIgnoreCase(contentRange)) {
            return contentLength;
        }
        throw new IOException("Expected a complete media response");
    }

    private static void checkSize(long size, long maxBytes) throws IOException {
        if (maxBytes <= 0 || size < -1 || size == 0 || size > maxBytes) {
            throw new IOException("Invalid media size");
        }
    }

    static void copy(InputStream source, OutputStream target, long expectedBytes, long maxBytes,
                     BooleanSupplier cancelled) throws IOException {
        checkSize(expectedBytes, maxBytes);
        long limit = expectedBytes == -1 ? maxBytes : expectedBytes;
        byte[] buffer = new byte[8192];
        long total = 0;
        while (true) {
            checkCancellation(cancelled);
            // Read at most one byte beyond the bound to detect oversized or misdeclared bodies.
            long remaining = limit - total;
            int length = remaining >= buffer.length ? buffer.length : (int) remaining + 1;
            int count = source.read(buffer, 0, length);
            checkCancellation(cancelled);
            if (count == -1) break;
            if (count <= 0 || count > remaining) throw new IOException("Invalid media body length");
            target.write(buffer, 0, count);
            total += count;
        }
        if (total == 0 || (expectedBytes != -1 && total != expectedBytes)) {
            throw new IOException("Incomplete media body");
        }
    }

    private static void checkCancellation(BooleanSupplier cancelled) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) {
            throw new InterruptedIOException("Media transfer cancelled");
        }
    }
}
