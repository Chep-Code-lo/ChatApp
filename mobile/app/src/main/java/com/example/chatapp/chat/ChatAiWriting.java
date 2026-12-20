package com.example.chatapp.chat;

import android.view.View;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import com.example.chatapp.R;
import com.example.chatapp.translation.TranslationPolicy;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.snackbar.Snackbar;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Draft edits are explicit and reversible. Suggestions never call the send handler. */
final class ChatAiWriting {
    private final ChatAi ai;
    private final EditText draft;
    private final HorizontalScrollView strip;
    private final ChipGroup chips;
    private boolean replies;
    private Snackbar undo;
    private long undoVersion;

    ChatAiWriting(ChatAi ai, EditText draft) {
        this.ai = ai;
        this.draft = draft;
        strip = ai.host.findViewById(R.id.chatAiStrip);
        chips = ai.host.findViewById(R.id.chatAiChips);
    }

    void menu() {
        String text = draft.getText().toString();
        ai.page(R.string.ai_write);
        ai.sheet.action(R.string.ai_replies, () -> replies(false));
        if (text.isBlank()) {
            ai.sheet.text(ai.host.getString(R.string.ai_draft_empty));
        } else {
            ai.sheet.label(R.string.ai_original);
            ai.sheet.text(text);
            ai.sheet.text(ai.host.getString(R.string.ai_draft_only));
            String[] names = ai.host.getResources().getStringArray(R.array.ai_modes);
            for (int i = 0; i < ChatAiState.MODES.size(); i++) {
                String mode = ChatAiState.MODES.get(i);
                ai.sheet.action(names[i], () -> {
                    if ("TRANSLATE".equals(mode)) {
                        ai.settings.chooseLanguage(code -> rewrite(text, mode, code, false));
                    } else rewrite(text, mode, "AUTO", false);
                });
            }
        }
        ai.sheet.action(R.string.ai_settings, ai.settings::open);
    }

    private void rewrite(String text, String mode, String target, boolean refresh) {
        if (text.length() > 4000) { ai.error(R.string.ai_write, R.string.ai_length, null); return; }
        Runnable retry = () -> rewrite(text, mode, target, true);
        ai.fetch(R.string.ai_write, "/ai/rewrite", "POST",
                Map.of("text", text, "mode", mode, "targetLanguage", target, "refresh", refresh), retry, result -> {
            String answer = result.optString("result", "");
            if (!mode.equals(result.optString("mode")) || answer.isBlank()) {
                ai.error(R.string.ai_write, R.string.ai_invalid, retry);
                return;
            }
            ai.page(R.string.ai_write);
            ai.sheet.label(R.string.ai_original);
            ai.sheet.text(text);
            ai.sheet.label(R.string.ai_proposed);
            ai.sheet.text(answer);
            ai.sheet.action(R.string.ai_apply, () -> {
                if (text.equals(answer)) { ai.sheet.close(); return; }
                if (apply(text, answer)) ai.sheet.close();
            });
            ai.sheet.copy(answer);
            ai.sheet.action(R.string.ai_regenerate, retry);
            ai.sheet.action(android.R.string.cancel, ai.sheet::close);
        });
    }

    private boolean apply(String expected, String replacement) {
        if (!ai.state.apply(expected, draft.getText().toString(), replacement)) {
            ai.toast(R.string.ai_draft_changed);
            return false;
        }
        setText(replacement);
        long version = ++undoVersion;
        if (undo != null) undo.dismiss();
        undo = Snackbar.make(draft, R.string.ai_inserted, Snackbar.LENGTH_LONG)
                .setAnchorView(ai.host.findViewById(R.id.chatComposerBar))
                .setAction(R.string.ai_undo, v -> {
                    if (version != undoVersion) return;
                    String previous = ai.state.undo(draft.getText().toString());
                    if (previous == null) ai.toast(R.string.ai_draft_changed);
                    else setText(previous);
                });
        undo.show();
        return true;
    }

    private void setText(String text) {
        draft.setText(text);
        draft.setSelection(draft.length());
        draft.requestFocus();
    }

    private void replies(boolean refresh) {
        if (!ai.context()) return;
        long newest = ai.state.newest;
        Runnable retry = () -> replies(true);
        if (newest == 0) { ai.error(R.string.ai_replies, R.string.ai_empty, null); return; }
        ai.fetch(R.string.ai_replies, ai.path + "replies", "POST",
                Map.of("messageId", Long.toString(newest), "language", "AUTO", "refresh", refresh), retry, result -> {
            if (newest != ai.state.newest) { ai.error(R.string.ai_replies, R.string.ai_changed, retry); return; }
            JSONArray array = result.optJSONArray("suggestions");
            Set<String> answers = new LinkedHashSet<>();
            for (int i = 0; array != null && i < array.length() && i < 3; i++) {
                JSONObject item = array.optJSONObject(i);
                String text = item == null ? "" : item.optString("text", "").strip();
                if (!text.isEmpty()) answers.add(text);
            }
            if (answers.size() != 3) { ai.error(R.string.ai_replies, R.string.ai_invalid, retry); return; }
            ai.sheet.close();
            clear();
            replies = true;
            for (String answer : answers) chip(answer, () -> {
                String current = draft.getText().toString();
                String prefix = current.isEmpty() || Character.isWhitespace(current.charAt(current.length() - 1))
                        ? current : current + " ";
                if (apply(current, prefix + answer)) clear();
            });
            chip(ai.host.getString(R.string.ai_regenerate), retry);
            chip(ai.host.getString(R.string.chat_close), this::clear);
        });
    }

    void invalidateReplies() { if (replies) clear(); }

    void offerTranslation(MessageRow row) {
        if (row == null || replies) return;
        clear();
        if (!TranslationPolicy.suggest(row.body, ai.settings.displayLanguage())) return;
        chip(ai.host.getString(R.string.ai_offer), () -> {
            clear();
            ai.translate(row.id);
        });
        chip(ai.host.getString(R.string.chat_close), this::clear);
    }

    private void chip(String text, Runnable action) {
        Chip chip = new Chip(ai.host);
        chip.setText(text);
        chip.setEnsureMinTouchTargetSize(true);
        chip.setOnClickListener(v -> action.run());
        chips.addView(chip);
        strip.setVisibility(View.VISIBLE);
    }

    void stop() {
        if (undo != null) {
            undo.dismiss();
            undo = null;
        }
        clear();
    }

    void clear() {
        replies = false;
        strip.setVisibility(View.GONE);
        chips.removeAllViews();
        strip.scrollTo(0, 0);
    }
}
