package com.example.chatapp.chat;

import androidx.lifecycle.ViewModel;
import java.util.ArrayDeque;
import java.util.List;

/** Room-scoped transient state. No drafts, questions or generated text go to preferences or saved state. */
public final class ChatAiState extends ViewModel {
    static final List<String> MODES = List.of("CORRECT_GRAMMAR", "REWRITE", "PROFESSIONAL", "POLITE",
            "FRIENDLY", "SHORTEN", "EXPAND", "ADD_EMOJI", "REMOVE_EMOJI", "TRANSLATE");
    private Object owner;
    private long room;
    private boolean captured;
    String unreadToken;
    long unread, newest;
    String question = "";
    final ArrayDeque<Long> auto = new ArrayDeque<>();
    private String before, applied;

    void bind(Object identity, long conversation) {
        if (owner != identity || room != conversation) {
            owner = identity;
            room = conversation;
            captured = false;
            unreadToken = before = applied = null;
            unread = newest = 0;
            question = "";
            auto.clear();
        }
    }

    void snapshot(String token, long count) {
        if (captured) return;
        captured = true;
        if (token != null && !token.isBlank() && count > 0) {
            unreadToken = token;
            unread = count;
        }
    }

    boolean apply(String original, String current, String result) {
        if (!current.equals(original) || result.isBlank() || current.equals(result)) return false;
        before = original;
        applied = result;
        return true;
    }

    String undo(String current) {
        String restore = current.equals(applied) ? before : null;
        applied = before = null;
        return restore;
    }

    boolean queue(long id) {
        if (id <= 0 || auto.contains(id) || auto.size() >= 3) return false;
        return auto.offer(id);
    }
}
