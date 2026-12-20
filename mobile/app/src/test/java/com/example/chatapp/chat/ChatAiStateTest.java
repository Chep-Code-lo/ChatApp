package com.example.chatapp.chat;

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

    @Test public void modesCoverEachDraftOperationExactlyOnce() {
        assertEquals(9, new HashSet<>(ChatAiState.MODES).size());
        assertFalse(ChatAiState.MODES.contains("TRANSLATE"));
        assertTrue(ChatAiState.MODES.contains("REMOVE_EMOJI"));
    }
}
