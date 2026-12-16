package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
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
