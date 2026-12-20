package com.example.chatapp.chat;

import com.example.chatapp.R;
import java.time.Instant;
import java.util.HashSet;
import org.junit.Test;
import static org.junit.Assert.*;

public class ChatAiStateTest {
    @Test public void neverOverwritesLaterDraftAndUndoIsConditional() {
        ChatAiState state = new ChatAiState();
        assertFalse(state.apply("first", "edited", "rewrite"));
        assertNull(state.undo("rewrite"));
        assertTrue(state.apply("first", "first", "second"));
        assertEquals("first", state.undo("second"));
        assertNull(state.undo("second"));
        assertTrue(state.apply("first", "first", "second"));
        assertNull(state.undo("edited again"));
        assertFalse(state.apply("first", "first", " "));
    }

    @Test public void initialUnreadBoundarySurvivesReceiptsButNeverCrossesRoomsOrSessions() {
        ChatAiState state = new ChatAiState();
        Object session = new Object();
        state.bind(session, 17);
        state.snapshot("before", 128);
        state.bind(session, 17);
        state.snapshot(null, 0);
        assertEquals("before", state.unreadToken);
        assertEquals(128, state.unread);
        state.question = "Private";
        state.bind(session, 18);
        assertNull(state.unreadToken);
        assertTrue(state.question.isEmpty());
        state.snapshot("other", 5);
        state.bind(new Object(), 18);
        assertNull(state.unreadToken);
    }

    @Test public void repliesStayOnTheNewestMessageEvenWhenItIsExcluded() {
        ChatAiState state = new ChatAiState();
        Object owner = new Object();
        state.bind(owner, 31);
        state.receive(1, "TEXT", false);
        long id = 1;
        for (String type : new String[]{"IMAGE", "VOICE", "VIDEO", "FILE"}) {
            state.receive(++id, type, false);
            state.receive(1, "TEXT", false);
            assertEquals(id, state.newest);
            assertEquals(R.string.ai_reply_needs_text, state.replyUnavailable);
        }
        state.receive(++id, "TEXT", true);
        assertEquals(R.string.ai_reply_excluded, state.replyUnavailable);
        state.receive(++id, "TEXT", false);
        assertEquals(0, state.replyUnavailable);
        state.receive(++id, "IMAGE", false);
        state.bind(owner, 32);
        assertEquals(0, state.newest);
        assertEquals(0, state.replyUnavailable);
    }

    @Test public void dateRangeUsesVietnamCalendarDaysWithAnExclusiveEnd() {
        long day = Instant.parse("2026-12-31T00:00:00Z").toEpochMilli();
        var range = ChatAiHistory.summaryRange(day, day);
        assertEquals("2026-12-30T17:00:00Z", range.get("start"));
        assertEquals("2026-12-31T17:00:00Z", range.get("end"));
        assertEquals("2027-01-01T17:00:00Z", ChatAiHistory.summaryRange(day, day + 86_400_000L).get("end"));
    }

    @Test public void modesCoverEachDraftOperationExactlyOnce() {
        assertEquals(9, new HashSet<>(ChatAiState.MODES).size());
        assertFalse(ChatAiState.MODES.contains("TRANSLATE"));
        assertTrue(ChatAiState.MODES.contains("REMOVE_EMOJI"));
    }
}
