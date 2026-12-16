package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ChatHistoryStateTest {
    private final ChatHistoryState state = new ChatHistoryState();

    @Test
    public void olderPagesAdvanceOnlyBefore() {
        assertFalse(state.applyPage(false, 80, "before-A", "sync-A"));
        assertFalse(state.applyPage(true, 50, "before-B", "ignored"));
        assertEquals("before-B", state.before());
        assertEquals("sync-A", state.after());
        state.applyPage(true, 20, "before-B", null);
        assertNull(state.before());
    }

    @Test
    public void gapUsesNextCursorThenResumesFromNewestSyncCursor() {
        state.applyPage(false, 80, "old", "sync-A");
        assertTrue(state.applyPage(false, 110, "next+==", "sync-B"));
        assertEquals("next+==", state.after());
        assertFalse(state.applyPage(false, 116, null, "sync-C"));
        assertEquals("sync-C", state.after());
        assertEquals("old", state.before());
    }

    @Test
    public void emptyAndStalePagesDoNotMoveSyncBackwards() {
        state.applyPage(false, 80, "old", "sync-A");
        assertFalse(state.applyPage(false, 0, null, null));
        assertFalse(state.applyPage(false, 70, "next", "stale"));
        assertEquals("sync-A", state.after());
        assertEquals("old", state.before());
    }

    @Test
    public void repeatedAfterDoesNotLoop() {
        state.applyPage(false, 80, null, "sync-A");
        assertFalse(state.applyPage(false, 90, "sync-A", "sync-B"));
        assertEquals("sync-B", state.after());
    }

    @Test
    public void readRequestsCoalesceAndDoNotExceedLoadedHistory() {
        state.applyPage(false, 50, null, "50");
        assertEquals(20, state.beginRead(20));
        assertEquals(0, state.beginRead(30));
        assertEquals(0, state.beginRead(60));
        state.finishRead(true);
        assertEquals(50, state.beginRead(10));
        state.finishRead(true);
        assertEquals(0, state.beginRead(45));
    }

    @Test
    public void failedReadRetriesHighestSeenMessageEvenAfterScrollingBack() {
        state.applyPage(false, 80, null, "80");
        assertEquals(40, state.beginRead(40));
        state.finishRead(true);
        assertEquals(60, state.beginRead(60));
        state.finishRead(false);
        assertEquals(60, state.beginRead(5));
        state.finishRead(true);
        assertEquals(0, state.beginRead(60));
    }
}
