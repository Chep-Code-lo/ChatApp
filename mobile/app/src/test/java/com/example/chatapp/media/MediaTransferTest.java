package com.example.chatapp.media;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import com.example.chatapp.media.MediaGalleryState.Kind;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;

public class MediaTransferTest {
    @Test public void enforcesPerKindAndThumbnailLimits() {
        long mib = 1024L * 1024;
        assertEquals(10 * mib, MediaTransfer.limit(Kind.IMAGE, false));
        assertEquals(10 * mib, MediaTransfer.limit(Kind.VOICE, false));
        assertEquals(25 * mib, MediaTransfer.limit(Kind.FILE, false));
        assertEquals(50 * mib, MediaTransfer.limit(Kind.VIDEO, false));
        assertEquals(mib, MediaTransfer.limit(Kind.IMAGE, true));
        assertEquals(mib, MediaTransfer.limit(Kind.VIDEO, true));
    }

    @Test public void fullResponseUsesKnownSizeOrChecksStreamAtRuntime() throws IOException {
        assertEquals(10, MediaTransfer.validate(200, null, 10, 10, 10));
        assertEquals(10, MediaTransfer.validate(200, null, -1, 10, 10));
        assertEquals(10, MediaTransfer.validate(200, null, 10, -1, 10));
        assertEquals(-1, MediaTransfer.validate(200, null, -1, -1, 10));
    }

    @Test public void onlyCompleteRangeCanBeOpenedAsWholeFile() throws IOException {
        assertEquals(10, MediaTransfer.validate(206, "bytes 0-9/10", 10, 10, 10));
        assertEquals(1, MediaTransfer.validate(206, "bytes 0-0/1", 1, -1, 10));
        for (String invalid : new String[]{null, "", "bytes 0-9/20", "bytes 1-10/11",
                "bytes 0-8/10", "bytes 0-9/*", "bytes 0-9/10, 10-11/12", "bytes */10"}) {
            assertThrows(IOException.class, () -> MediaTransfer.validate(206, invalid, 10, -1, 20));
        }
        assertThrows(IOException.class, () -> MediaTransfer.validate(206, "bytes 0-9/10", -1, 10, 20));
        assertThrows(IOException.class, () -> MediaTransfer.validate(206, "bytes 0-9/10", 10, 11, 20));
        assertThrows(IOException.class, () -> MediaTransfer.validate(200, "bytes 0-9/10", 10, 10, 20));
    }

    @Test public void rejectsErrorResponsesEvenWithValidLookingLengths() {
        for (int code : new int[]{204, 302, 304, 401, 403, 404, 416, 500}) {
            assertThrows(IOException.class, () -> MediaTransfer.validate(code, null, 10, 10, 10));
        }
        assertThrows(IOException.class, () -> MediaTransfer.validate(416, "bytes */10", -1, 10, 20));
    }

    @Test public void rejectsBadDeclarationsBeforeReading() {
        for (long size : new long[]{-2, 0, 11, Long.MAX_VALUE}) {
            assertThrows(IOException.class, () -> MediaTransfer.validate(200, null, size, -1, 10));
            assertThrows(IOException.class, () -> MediaTransfer.validate(200, null, -1, size, 10));
            ByteArrayInputStream input = new ByteArrayInputStream(new byte[10]);
            assertThrows(IOException.class, () -> MediaTransfer.copy(input, new ByteArrayOutputStream(),
                    size, 10, () -> false));
            assertEquals(10, input.available());
        }
        assertThrows(IOException.class, () -> MediaTransfer.validate(200, null, 9, 10, 10));
        assertThrows(IOException.class, () -> MediaTransfer.validate(200, null, -1, -1, 0));
    }

    @Test public void preservesAllChunksAtLimitWithOrWithoutLength() throws IOException {
        byte[] input = new byte[16385];
        input[8192] = 5;
        input[16384] = 12;
        for (long expected : new long[]{input.length, -1}) {
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            MediaTransfer.copy(new ByteArrayInputStream(input), output, expected, input.length, () -> false);
            assertArrayEquals(input, output.toByteArray());
        }
    }

    @Test public void rejectsEmptyTruncatedAndOverlongStreams() {
        assertThrows(IOException.class, () -> MediaTransfer.copy(new ByteArrayInputStream(new byte[0]),
                new ByteArrayOutputStream(), -1, 10, () -> false));
        assertThrows(IOException.class, () -> MediaTransfer.copy(new ByteArrayInputStream(new byte[9]),
                new ByteArrayOutputStream(), 10, 10, () -> false));
        for (long expected : new long[]{-1, 4}) {
            ByteArrayInputStream input = new ByteArrayInputStream(new byte[100]);
            ByteArrayOutputStream output = new ByteArrayOutputStream();
            assertThrows(IOException.class, () -> MediaTransfer.copy(input, output, expected, 10, () -> false));
            assertEquals(expected == -1 ? 89 : 95, input.available());
            assertEquals(0, output.size());
        }
    }

    @Test public void cancellationBeforeReadOrWhileReadingStopsWrites() {
        AtomicBoolean cancelled = new AtomicBoolean(true);
        ByteArrayInputStream input = new ByteArrayInputStream(new byte[5]) {
            @Override public int read(byte[] bytes, int offset, int length) {
                cancelled.set(true);
                return super.read(bytes, offset, length);
            }
        };
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        assertThrows(InterruptedIOException.class, () -> MediaTransfer.copy(input, output, 5, 5, cancelled::get));
        assertEquals(5, input.available());
        cancelled.set(false);
        assertThrows(InterruptedIOException.class, () -> MediaTransfer.copy(input, output, 5, 5, cancelled::get));
        assertEquals(0, output.size());
    }
}
