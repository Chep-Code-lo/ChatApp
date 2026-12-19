package com.example.chatapp.chat;

import static org.junit.Assert.*;

import java.util.List;
import java.util.UUID;
import org.junit.Test;

public class ChatAttachmentOutboxTest {
    private final ChatOutbox box = new ChatOutbox();
    private final ChatAttachment photo = new ChatAttachment("9007199254740993", "IMAGE",
            "photo.jpg", "image/jpeg", 1024, false);

    @Test public void repeatedHandoffCannotSendAgainOrMoveToAnotherRoom() {
        ChatOutbox.Draft first = box.queueAttachment(17, photo);
        assertNull(box.queueAttachment(17, photo));
        assertNull(box.queueAttachment(18, photo));
        assertFalse(box.acknowledge(18, first));
        assertEquals(List.of(first), box.snapshot(17));
        assertTrue(box.snapshot(18).isEmpty());
        assertTrue(box.acknowledge(17, first));
        assertNull(box.queueAttachment(17, photo));
        assertTrue(box.snapshot(17).isEmpty());
    }

    @Test public void retryKeepsOriginalPayloadAndOnlyOneAttemptCanWin() {
        ChatOutbox.Draft pending = box.queueAttachment(17, photo);
        assertTrue(box.fail(pending, ChatOutbox.Failure.RETRYABLE));
        ChatOutbox.Draft failed = box.find(pending.id);
        ChatOutbox.Draft retry = box.retry(failed);
        assertNull(box.retry(failed));
        assertFalse(box.fail(pending, ChatOutbox.Failure.CONFLICT));
        assertEquals(UUID.fromString(pending.id).toString(), retry.id);
        assertEquals(pending.localId, retry.localId);
        assertSame(photo, retry.attachment);
        assertEquals("9007199254740993", retry.attachment.fileId);
        assertNull(retry.text);
        assertNull(retry.reply);
        assertTrue(box.fail(retry, ChatOutbox.Failure.CONFLICT));
        assertNull(box.retry(box.find(retry.id)));
    }

    @Test public void localAttachmentAndTextDoNotReplaceEachOther() {
        ChatOutbox.Draft first = box.queueAttachment(17, photo);
        ChatOutbox.Draft text = box.queue(17, "photo.jpg");
        ChatOutbox.Draft second = box.queueAttachment(17,
                new ChatAttachment("4", "IMAGE", "photo.jpg", "image/jpeg", 1024, false));
        assertSame(text, box.matching(17, "photo.jpg"));
        assertEquals(List.of(first, text, second), box.snapshot(17));
        assertTrue(box.acknowledge(17, first));
        assertEquals(List.of(text, second), box.snapshot(17));
    }

    @Test public void acceptsOnlyCanonicalStringIdsAndPickerTypes() {
        for (String id : List.of("", "0003", "0", "-1", "3 ", "9223372036854775808")) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ChatAttachment(id, "FILE", "", "", 1, false));
        }
        for (String type : List.of("TEXT", "VOICE", "image", "OTHER")) {
            assertThrows(IllegalArgumentException.class,
                    () -> new ChatAttachment("9", type, "", "", 1, false));
        }
    }
}
