package com.example.chatapp.chat;

import com.example.chatapp.translation.TranslationPolicy;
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

    @Test public void boundedBatchDedupesAndDoesNotFollowAccountChanges() {
        ChatAiState state = new ChatAiState();
        state.bind(new Object(), 17);
        assertTrue(state.queue(1));
        assertFalse(state.queue(1));
        assertFalse(state.queue(-2));
        assertTrue(state.queue(2));
        assertTrue(state.queue(3));
        assertFalse(state.queue(4));
        assertEquals(1L, state.auto.remove().longValue());
        state.bind(new Object(), 17);
        assertTrue(state.auto.isEmpty());
    }

    @Test public void recognizesForeignScriptsConservativelyOnDevice() {
        assertTrue(TranslationPolicy.suggest("Hello there!", "vi"));
        assertTrue(TranslationPolicy.suggest("Xin chào bạn", "en"));
        assertTrue(TranslationPolicy.suggest("こんにちは", "vi"));
        assertTrue(TranslationPolicy.suggest("안녕하세요", "vi"));
        assertTrue(TranslationPolicy.suggest("สวัสดี", "vi"));
        assertTrue(TranslationPolicy.suggest("Merci beaucoup", "vi"));
        assertFalse(TranslationPolicy.suggest("早上好", "zh-Hant"));
        assertFalse(TranslationPolicy.suggest("https://example.invalid/hello", "vi"));
        assertFalse(TranslationPolicy.suggest("hi", "vi"));
        assertFalse(TranslationPolicy.suggest("123456", "vi"));
    }

    @Test public void modesCoverEachDraftOperationExactlyOnce() {
        assertEquals(10, new HashSet<>(ChatAiState.MODES).size());
        assertTrue(ChatAiState.MODES.contains("TRANSLATE"));
        assertTrue(ChatAiState.MODES.contains("REMOVE_EMOJI"));
    }
}
