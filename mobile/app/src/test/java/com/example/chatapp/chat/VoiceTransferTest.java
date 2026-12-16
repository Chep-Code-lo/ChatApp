package com.example.chatapp.chat;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import org.junit.Test;

public class VoiceTransferTest {
    @Test
    public void unknownLengthCopiesEveryChunk() throws IOException {
        byte[] bytes = new byte[16385];
        bytes[16384] = 7;
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        VoiceTransfer.copy(new ByteArrayInputStream(bytes), output, -1);
        assertArrayEquals(bytes, output.toByteArray());
    }

    @Test
    public void sharedPlaybackAcceptsMoreThanLegacyFiveMiB() throws IOException {
        int length = 5 * 1024 * 1024 + 1;
        VoiceTransfer.validateResponse(206, length, "bytes 0-" + (length - 1) + "/" + length);
        VoiceTransfer.copy(new ByteArrayInputStream(new byte[length]), OutputStream.nullOutputStream(), length);
    }

    @Test
    public void acceptsExactLimit() throws IOException {
        VoiceTransfer.copy(new ByteArrayInputStream(new byte[VoiceTransfer.MAX_BYTES]),
                OutputStream.nullOutputStream(), VoiceTransfer.MAX_BYTES);
    }

    @Test
    public void oversizedStreamCannotBypassLimitWithoutContentLength() {
        byte[] bytes = new byte[VoiceTransfer.MAX_BYTES + 1];
        assertThrows(IOException.class, () -> VoiceTransfer.copy(
                new ByteArrayInputStream(bytes), OutputStream.nullOutputStream(), -1));
    }

    @Test
    public void oversizedDeclaredLengthFailsBeforeReading() {
        ByteArrayInputStream input = new ByteArrayInputStream(new byte[3]);
        assertThrows(IOException.class, () -> VoiceTransfer.copy(
                input, OutputStream.nullOutputStream(), VoiceTransfer.MAX_BYTES + 1));
        assertEquals(3, input.available());
    }

    @Test
    public void rejectsEmptyOrTruncatedRecording() {
        assertThrows(IOException.class, () -> VoiceTransfer.copy(
                new ByteArrayInputStream(new byte[0]), OutputStream.nullOutputStream(), -1));
        assertThrows(IOException.class, () -> VoiceTransfer.copy(
                new ByteArrayInputStream(new byte[10]), OutputStream.nullOutputStream(), 11));
    }
}
