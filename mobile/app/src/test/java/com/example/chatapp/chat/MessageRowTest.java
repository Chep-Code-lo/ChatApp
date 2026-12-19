package com.example.chatapp.chat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class MessageRowTest {
    @Test
    public void repeatedMessageHasUnchangedContent() {
        MessageRow row = new MessageRow(8, true, "An", "Hello", "11:22", false);
        assertTrue(row.sameContent(new MessageRow(8, true, "An", "Hello", "11:22", false)));
        assertFalse(row.sameContent(new MessageRow(8, true, "An", "Hi", "11:22", false)));
    }

    @Test
    public void onlyOutgoingMessagesThroughTheMarkerAreRead() {
        MessageRow sent = new MessageRow(8, true, "An", "Hi", "11:22", false);
        MessageRow received = new MessageRow(7, false, "Binh", "Hi", "11:21", false);
        assertFalse(sent.isRead(7));
        assertTrue(sent.isRead(8));
        assertTrue(sent.isRead(9));
        assertFalse(received.isRead(9));
    }

    @Test
    public void playbackChangeRequiresRebindingEvenWithIdenticalText() {
        MessageRow audio = new MessageRow(8, false, "An", "Voice", "11:22", true);
        MessageRow text = new MessageRow(8, false, "An", "Voice", "11:22", false);
        assertFalse(audio.sameContent(text));
        assertTrue(audio.canPlay());
        assertFalse(text.canPlay());
        assertFalse(new MessageRow(0, false, "An", "Voice", "11:22", true).canPlay());
    }

    @Test
    public void updatesToSenderAndTimeRequireRebinding() {
        MessageRow row = new MessageRow(8, false, "An", "Hi", "11:22", false);
        assertFalse(row.sameContent(new MessageRow(8, false, "Anh", "Hi", "11:22", false)));
        assertFalse(row.sameContent(new MessageRow(8, false, "An", "Hi", "11:23", false)));
        assertFalse(row.sameContent(new MessageRow(8, true, "An", "Hi", "11:22", false)));
    }
}
