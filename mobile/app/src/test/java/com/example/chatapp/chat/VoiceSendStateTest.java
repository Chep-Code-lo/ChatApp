package com.example.chatapp.chat;

import static org.junit.Assert.*;
import java.io.IOException;
import org.junit.Test;

public class VoiceSendStateTest {
    @Test
    public void sendRetryDoesNotUploadAgain() throws Exception {
        VoiceSendState state = new VoiceSendState();
        String clientId = state.clientId;
        assertEquals("41", state.uploadedFile(() -> "41"));
        assertEquals("41", state.uploadedFile(() -> { throw new AssertionError("duplicate upload"); }));
        assertEquals(clientId, state.clientId);
    }

    @Test
    public void failedUploadCanBeRetried() throws Exception {
        VoiceSendState state = new VoiceSendState();
        assertThrows(IOException.class, () -> state.uploadedFile(() -> { throw new IOException(); }));
        assertThrows(IOException.class, () -> state.uploadedFile(() -> " "));
        assertEquals("42", state.uploadedFile(() -> "42"));
    }

    @Test
    public void invalidFileIdIsNotCachedDuringRetry() throws Exception {
        String[] invalidIds = {null, "", " ", "0", "-1", "01", "+1", "abc", "9223372036854775808"};
        for (String invalidId : invalidIds) {
            VoiceSendState state = new VoiceSendState();
            String originalClientId = state.clientId;

            assertThrows("Invalid file ID: " + invalidId, IOException.class,
                    () -> state.uploadedFile(() -> invalidId));
            assertEquals("42", state.uploadedFile(() -> "42"));
            assertEquals("42", state.uploadedFile(() -> { throw new AssertionError("duplicate upload"); }));
            assertEquals(originalClientId, state.clientId);
        }
    }

    @Test
    public void acceptsOnlyCompleteVoiceDownloads() throws Exception {
        VoiceTransfer.validateResponse(200, -1, null);
        VoiceTransfer.validateResponse(206, 10, "bytes 0-9/10");
        assertThrows(IOException.class, () -> VoiceTransfer.validateResponse(206, 10, "bytes 0-9/20"));
        assertThrows(IOException.class, () -> VoiceTransfer.validateResponse(206, 10, "bytes 1-10/11"));
        assertThrows(IOException.class, () -> VoiceTransfer.validateResponse(416, 0, null));
    }

    @Test
    public void sharedLimitDoesNotChangeDirectUploadLimit() {
        assertEquals(10 * 1024 * 1024, VoiceTransfer.MAX_BYTES);
        assertEquals(5 * 1024 * 1024, VoiceTransfer.DIRECT_MAX_BYTES);
        assertEquals(300000, VoiceTransfer.MAX_DURATION_MS);
    }
}
