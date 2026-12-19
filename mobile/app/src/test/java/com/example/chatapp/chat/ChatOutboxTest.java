package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.junit.Before;
import org.junit.Test;

public class ChatOutboxTest {

    private ChatOutbox outbox;

    @Before
    public void setUp() {
        outbox = new ChatOutbox();
    }

    @Test public void unicodeCountsCodePointsAndKeepsWhitespace() {
        String emoji = new String(Character.toChars(0x1F603));
        String text = " " + emoji.repeat(3998) + "\n";
        assertEquals(text, outbox.queue(2, text).text);
        assertTrue(ChatOutbox.validText(emoji.repeat(4000)));
        assertFalse(ChatOutbox.validText(text + emoji));
        assertFalse(ChatOutbox.validText(" \t\n"));
        assertThrows(IllegalArgumentException.class, () -> outbox.queue(2, text + "a"));
    }

    @Test public void retryRetainsIdentityWithoutReplacingANewerMessage() {
        ChatOutbox.Draft first = outbox.queue(1, "  Hello\n");
        ChatOutbox.Draft second = outbox.queue(1, "Next");
        assertTrue(outbox.fail(first, ChatOutbox.Failure.RETRYABLE));
        ChatOutbox.Draft failed = outbox.find(first.id);
        ChatOutbox.Draft retry = outbox.retry(failed);
        assertEquals(first.id, retry.id);
        assertEquals(first.text, retry.text);
        assertEquals(first.createdAt, retry.createdAt);
        assertEquals(first.localId, retry.localId);
        assertNotEquals(first.localId, second.localId);
        assertEquals(List.of(retry, second), outbox.snapshot(1));
        assertNull(outbox.retry(failed));
        assertFalse(outbox.fail(first, ChatOutbox.Failure.CONFLICT));
        assertTrue(outbox.acknowledge(1, retry));
        assertEquals(List.of(second), outbox.snapshot(1));
    }

    @Test public void matchingUsesReplyTargetNotTheMutableDisplayPreview() {
        ChatReply first = new ChatReply(9007199254740993L, "An", "Original");
        ChatReply second = new ChatReply(9007199254740992L, "An", "Original");
        ChatReply renamed = new ChatReply(first.messageId, "New name", "Shorter");
        ChatOutbox.Draft one = outbox.queue(17, "OK", first);
        assertNull(outbox.matching(17, "OK"));
        assertSame(one, outbox.queue(17, "OK", renamed));
        assertSame(first, one.reply);
        ChatOutbox.Draft two = outbox.queue(17, "OK", second);
        ChatOutbox.Draft plain = outbox.queue(17, "OK");
        assertNotEquals(one.id, two.id);
        assertNotEquals(plain.id, one.id);
        assertNull(plain.reply);
        assertSame(plain, outbox.matching(17, "OK"));
        assertSame(two, outbox.matching(17, "OK", second));
        assertNull(outbox.matching(18, "OK", first));
    }

    @Test public void retryPreservesOriginalReplyAndCannotReplaceANewerDraft() {
        ChatReply reply = new ChatReply(Long.MAX_VALUE, "An", "Original");
        ChatOutbox.Draft sent = outbox.queue(17, "  OK\n", reply);
        assertTrue(outbox.fail(sent, ChatOutbox.Failure.RETRYABLE));
        ChatOutbox.Draft failed = outbox.find(sent.id);
        assertSame(reply, failed.reply);
        ChatOutbox.Draft plain = outbox.queue(17, sent.text);
        ChatOutbox.Draft retry = outbox.retry(failed);
        assertSame(reply, retry.reply);
        assertEquals(sent.id, retry.id);
        assertEquals(sent.text, retry.text);
        assertFalse(outbox.acknowledge(17, sent));
        assertTrue(outbox.fail(retry, ChatOutbox.Failure.REPLY_MISSING));
        assertNull(outbox.retry(outbox.find(retry.id)));
        assertSame(plain, outbox.matching(17, sent.text));
    }

    @Test public void terminalFailureIsNeverResubmittedByRetry() {
        for (ChatOutbox.Failure failure : List.of(ChatOutbox.Failure.CONFLICT,
                ChatOutbox.Failure.GROUP_CLOSED, ChatOutbox.Failure.REJECTED)) {
            ChatOutbox.Draft draft = outbox.queue(1, "one");
            assertFalse(outbox.discard(draft));
            assertTrue(outbox.fail(draft, failure));
            ChatOutbox.Draft failed = outbox.find(draft.id);
            assertSame(failed, outbox.queue(1, "one"));
            assertNull(outbox.retry(failed));
            assertTrue(outbox.discard(failed));
            assertNull(outbox.find(draft.id));
        }
    }

    @Test public void onlyConfirmedServerRowsCanBecomeRead() {
        ChatOutbox.Draft attempt = outbox.queue(1, "Hi");
        MessageRow pending = new MessageRow(attempt, "12:01");
        assertEquals(MessageRow.Delivery.PENDING, pending.delivery);
        assertTrue(pending.id < -1);
        assertFalse(pending.isRead(50));
        outbox.fail(attempt, ChatOutbox.Failure.RETRYABLE);
        MessageRow failed = new MessageRow(outbox.find(attempt.id), "12:01");
        assertEquals(MessageRow.Delivery.FAILED, failed.delivery);
        assertFalse(failed.sameContent(pending));
        assertFalse(failed.isRead(50));
        MessageRow sent = new MessageRow(50, true, "", "Hi", "12:01", false);
        assertEquals(MessageRow.Delivery.SENT, sent.delivery);
        assertTrue(sent.isRead(50));
    }

    @Test
    public void retainsMessageIdWhenRetryingSameContent() {
        ChatOutbox.Draft first = outbox.queue(1, "Hello");
        ChatOutbox.Draft retry = outbox.queue(1, "Hello");

        assertSame(first, retry);
        assertEquals(first.id, retry.id);
        assertEquals(first.id, UUID.fromString(first.id).toString());
    }

    @Test
    public void generatesNewMessageIdWhenContentChanges() {
        ChatOutbox.Draft first = outbox.queue(1, "Hello");
        ChatOutbox.Draft edited = outbox.queue(1, "Hello World");

        assertNotEquals(first.id, edited.id);
        assertSame(edited, outbox.pending(1));
    }

    @Test
    public void lateAcknowledgementDoesNotRemoveNewDraft() {
        ChatOutbox.Draft first = outbox.queue(1, "First");
        ChatOutbox.Draft second = outbox.queue(1, "Second");

        outbox.acknowledge(1, first);

        assertSame(second, outbox.pending(1));
    }

    @Test
    public void generatesNewMessageIdAfterAcknowledgement() {
        ChatOutbox.Draft first = outbox.queue(1, "Hello");

        outbox.acknowledge(1, first);

        assertNull(outbox.pending(1));

        ChatOutbox.Draft second = outbox.queue(1, "Hello");

        assertNotEquals(first.id, second.id);
    }

    @Test
    public void keepsDraftsIndependentAcrossConversations() {
        ChatOutbox.Draft first = outbox.queue(1, "Hello");
        ChatOutbox.Draft second = outbox.queue(2, "Hello");

        assertNotEquals(first.id, second.id);

        outbox.acknowledge(1, first);

        assertNull(outbox.pending(1));
        assertSame(second, outbox.pending(2));
    }

    @Test
    public void rejectsInvalidConversationId() {
        assertThrows(
                IllegalArgumentException.class,
                () -> outbox.queue(0, "Hello")
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> outbox.queue(-1, "Hello")
        );
    }

    @Test
    public void rejectsNullEmptyAndBlankText() {
        assertThrows(
                IllegalArgumentException.class,
                () -> outbox.queue(1, null)
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> outbox.queue(1, "")
        );

        assertThrows(
                IllegalArgumentException.class,
                () -> outbox.queue(1, "   ")
        );

        assertNull(outbox.pending(1));
    }

    @Test
    public void acceptsMaximumTextLength() {
        String text = "a".repeat(4000);

        ChatOutbox.Draft draft = outbox.queue(1, text);

        assertEquals(text, draft.text);
        assertSame(draft, outbox.pending(1));
    }

    @Test
    public void rejectsOversizedTextWithoutReplacingExistingDraft() {
        ChatOutbox.Draft existing = outbox.queue(1, "Hello");
        String oversizedText = "a".repeat(4001);

        assertThrows(
                IllegalArgumentException.class,
                () -> outbox.queue(1, oversizedText)
        );

        assertSame(existing, outbox.pending(1));
    }

    @Test
    public void concurrentRetriesReturnSameDraft() throws Exception {
        int workerCount = 8;

        ExecutorService executor = Executors.newFixedThreadPool(workerCount);
        CountDownLatch ready = new CountDownLatch(workerCount);
        CountDownLatch start = new CountDownLatch(1);

        List<Future<ChatOutbox.Draft>> results = new ArrayList<>();

        try {
            for (int i = 0; i < workerCount; i++) {
                results.add(executor.submit(() -> {
                    ready.countDown();

                    if (!start.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Start timeout");
                    }

                    return outbox.queue(1, "Hello");
                }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS));

            start.countDown();

            ChatOutbox.Draft first = results.get(0)
                    .get(5, TimeUnit.SECONDS);

            for (Future<ChatOutbox.Draft> result : results) {
                assertSame(first, result.get(5, TimeUnit.SECONDS));
            }

            assertSame(first, outbox.pending(1));
        } finally {
            start.countDown();
            executor.shutdownNow();
        }
    }
}
