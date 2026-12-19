package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public class ChatReplyTest {
    @Test public void previewStopsAfter100CodePointsWithoutSplittingAnEmoji() {
        String limit = "a".repeat(99) + "\uD83D\uDE03";
        ChatReply reply = new ChatReply(7, "An", limit + "b");
        assertEquals(limit, reply.preview);
        assertEquals("", new ChatReply(7, null, null).preview);
        assertThrows(IllegalArgumentException.class, () -> new ChatReply(-2, "An", "Local draft"));
    }

    @Test public void bubbleIsReboundWhenOnlyTheServerQuoteChanges() {
        MessageRow row = sent(new ChatReply(7, "An", "One"));
        assertTrue(row.sameContent(sent(new ChatReply(7, "An", "One"))));
        assertFalse(row.sameContent(sent(new ChatReply(7, "An", "Two"))));
        assertFalse(row.sameContent(sent(new ChatReply(6, "An", "One"))));
        assertFalse(row.sameContent(sent(null)));
    }

    private static MessageRow sent(ChatReply reply) {
        return new MessageRow(8, true, "Me", "Reply", "11:22", false, null, reply);
    }
}
