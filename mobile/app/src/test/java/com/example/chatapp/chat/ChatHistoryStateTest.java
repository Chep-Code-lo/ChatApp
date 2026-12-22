package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class ChatHistoryStateTest {
    private final ChatHistoryState state = new ChatHistoryState();

    @Test
    public void resultNewerThanLoadedHistoryUsesAfterUntilTheTargetIsPresent() {
        state.applyPage(false, 100, "older", "sync100");
        state.seek(145);
        assertFalse(state.seekBefore());
        assertTrue(state.applyPage(false, 130, "after130", "sync130"));
        assertEquals(ChatHistoryState.SearchStep.MORE, state.locate(false, 71));
        assertFalse(state.seekBefore());
        assertEquals("after130", state.after());
        assertEquals(0, state.beginRead(130));
        state.applyPage(false, 155, null, "sync155");
        assertEquals(ChatHistoryState.SearchStep.FOUND, state.locate(true, 71));
        assertEquals("older", state.before());
        assertEquals("sync155", state.after());
    }

    @Test
    public void anEmptyAfterPageDoesNotPreventSeekingIntoOlderHistory() {
        state.applyPage(false, 100, "older", "sync100");
        state.seek(20);
        state.applyPage(false, 0, null, null);
        assertEquals(ChatHistoryState.SearchStep.MORE, state.locate(false, 71));
        assertTrue(state.seekBefore());
        assertEquals("older", state.before());
        assertEquals("sync100", state.after());
    }

    @Test
    public void receiptsSeparateMyOtherDeviceFromPeerAndNeverRegressOnRest() {
        state.applyPage(false, 95, null, "sync");
        state.setPeer(22, 42);
        assertFalse(state.readReceipt(11, 11, 84));
        assertEquals(0, state.beginRead(84));
        assertFalse(state.readReceipt(11, 33, 91));
        assertTrue(state.readReceipt(11, 22, 94));
        assertFalse(state.readReceipt(11, 22, 79));
        state.setPeer(22, 85);
        assertEquals(94, state.peerRead());
        assertEquals(85, state.beginRead(85));
        assertEquals("sync", state.after());
    }

    @Test
    public void groupReceiptsNeverMarkAllMembersAsHavingRead() {
        state.setPeer(0, 0);
        assertFalse(state.readReceipt(11, 22, 76));
        assertEquals(0, state.peerRead());
    }

    @Test
    public void seekingUsesBeforeWithoutReadingNewerMessagesOrChangingSync() {
        state.seek(17);
        state.applyPage(false, 90, "before-1", "latest");
        assertEquals(ChatHistoryState.SearchStep.MORE, state.locate(false, 61));
        assertEquals(0, state.beginRead(90));
        state.applyPage(true, 60, "before-2", "older");
        assertEquals(ChatHistoryState.SearchStep.MORE, state.locate(false, 31));
        state.applyPage(true, 30, null, "oldest");
        assertEquals(ChatHistoryState.SearchStep.FOUND, state.locate(true, 1));
        assertEquals(0, state.target());
        assertEquals("latest", state.after());
        assertNull(state.before());
        assertEquals(17, state.beginRead(17));
    }

    @Test
    public void distantSearchPausesAndStopsOnRepeatedCursor() {
        state.seek(2);
        for (int i = 0; i < 5; i++) {
            state.applyPage(i > 0, 200 - i * 30, "p" + i, "s" + i);
            assertEquals(i == 4 ? ChatHistoryState.SearchStep.PAUSE : ChatHistoryState.SearchStep.MORE,
                    state.locate(false, 171 - i * 30));
        }
        assertEquals("s0", state.after());
        assertEquals("p4", state.before());
        state.applyPage(true, 50, "p4", "stale");
        assertEquals(ChatHistoryState.SearchStep.MISSING, state.locate(false, 21));
        assertEquals(0, state.beginRead(200));
    }

    @Test
    public void missingSearchTargetStopsWhenPagePassesItsId() {
        state.seek(55);
        state.applyPage(false, 70, "before", "sync");
        assertEquals(ChatHistoryState.SearchStep.MISSING, state.locate(false, 40));
        assertEquals(0, state.beginRead(70));
    }

    @Test
    public void serverReceiptPreventsRedundantReadsAndNeverRegresses() {
        state.applyPage(false, 90, null, "sync");
        state.confirmRead(50);
        state.confirmRead(32);
        assertEquals(0, state.beginRead(49));
        assertEquals(60, state.beginRead(60));
        state.finishRead(false);
        assertEquals(0, state.beginRead(0));
        state.confirmRead(70);
        assertEquals(0, state.beginRead(60));
        assertEquals(75, state.beginRead(75));
    }

    @Test
    public void firstEmptyPageCanLaterAcquireSyncAndHistoryCursors() {
        state.applyPage(false, 0, null, null);
        assertNull(state.after());
        state.applyPage(false, 30, "old", "sync");
        assertEquals("sync", state.after());
        assertEquals("old", state.before());
        assertTrue(state.applyPage(false, 60, "after60", "after60"));
        assertFalse(state.applyPage(false, 0, null, null));
        assertEquals("after60", state.after());
        assertEquals("old", state.before());
    }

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

    @Test public void retryKeepsCursorAndDetailUntilForwardSyncSucceeds() {
        ChatHistoryState state = new ChatHistoryState();
        assertTrue(state.takeDetail(false));
        state.applyPage(false, 40, null, "40");
        assertFalse(state.takeDetail(false));
        state.invalidateDetail();
        assertEquals(1000, state.syncFailed(state.takeDetail(false)));
        state.applyPage(true, 20, null, null);
        assertTrue(state.needsRetry());
        assertEquals("40", state.after());
        assertEquals(40, state.beginRead(90));
        assertTrue(state.takeDetail(false));
        assertEquals(2000, state.syncFailed(false));
        state.applyPage(false, 90, null, "90");
        assertFalse(state.needsRetry());
        assertEquals("90", state.after());
    }

    @Test public void reconnectSurvivesAnOlderSearchPageAndASecondNetworkFailure() {
        state.applyPage(false, 40, "before-40", "sync-40");
        state.applyPage(false, 70, "after-70", "sync-70");
        state.seek(10);
        state.applyPage(true, 11, "before-10", "old");
        assertEquals(ChatHistoryState.SearchStep.FOUND, state.locate(true, 1));
        assertTrue(state.hasContinuation());
        assertEquals("after-70", state.after());
        state.syncFailed(false);
        state.invalidateDetail();
        assertTrue(state.takeDetail(false));
        assertEquals("after-70", state.after());
        state.applyPage(false, 75, null, "sync-75");
        assertEquals("before-10", state.before());
        assertEquals("sync-75", state.after());
        assertFalse(state.hasContinuation());
        assertFalse(state.needsRetry());
    }
}
