package com.example.chatapp.chat;

import androidx.lifecycle.ViewModel;
import com.example.chatapp.R;
import java.util.List;

/** Room-scoped transient state. No drafts, questions or generated text go to preferences or saved state. */
public final class ChatAiState extends ViewModel {
    static final List<String> MODES = List.of("CORRECT_GRAMMAR", "REWRITE", "PROFESSIONAL", "POLITE",
            "FRIENDLY", "SHORTEN", "EXPAND", "ADD_EMOJI", "REMOVE_EMOJI");
    private Object owner;
    private long room;
    private boolean captured;
    String unreadToken;
    long unread, newest;
    int replyUnavailable;
    String question = "";
    private String before, applied;

    void bind(Object identity, long conversation) {
        if (owner != identity || room != conversation) {
            owner = identity;
            room = conversation;
            captured = false;
            unreadToken = before = applied = null;
            unread = newest = 0;
            replyUnavailable = 0;
            question = "";
        }
    }

    // Never redirect a suggestion to an older text when the actual latest message is excluded.
    void receive(long id, String type, boolean forwarded) {
        if (id <= newest) return;
        newest = id;
        replyUnavailable = !"TEXT".equals(type) ? R.string.ai_reply_needs_text
                : forwarded ? R.string.ai_reply_excluded : 0;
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
}
