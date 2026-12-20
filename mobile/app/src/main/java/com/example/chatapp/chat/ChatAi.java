package com.example.chatapp.chat;

import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import androidx.lifecycle.ViewModelProvider;
import com.example.chatapp.R;
import com.example.chatapp.core.utils.QuantityText;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Shared by DIRECT and GROUP. The coordinator cannot send messages or advance read receipts. */
final class ChatAi {
    final ChatConversationActivity host;
    final long room;
    final String path;
    final ChatAiSettings settings;
    final ChatAiState state;
    final ChatAiSheet sheet;
    final ChatAiHistory history;
    private final ChatAiWriting writing;
    private final ChatAiRequests requests;
    private final MessageAdapter adapter;

    ChatAi(ChatConversationActivity host, long room, EditText composer, MessageAdapter adapter,
           LongConsumer locate) {
        this.host = host;
        this.room = room;
        this.path = "/conversations/" + room + "/ai/";
        this.adapter = adapter;
        requests = new ChatAiRequests(host);
        state = new ViewModelProvider(host).get(ChatAiState.class);
        state.bind(host.sessionIdentity(), room);
        history = new ChatAiHistory(this, locate);
        sheet = new ChatAiSheet(host, requests::cancel);
        settings = new ChatAiSettings(host, sheet, requests, room, this::stopSuggestions);
        writing = new ChatAiWriting(this, composer);
        host.findViewById(R.id.chatAiMenu).setOnClickListener(v -> menu());
        host.findViewById(R.id.chatAiWrite).setOnClickListener(v -> writing.menu());
        // Reserve room for the title on compact displays. Keep every toolbar action reachable.
        View actions = host.findViewById(R.id.chatToolbarActions);
        int touch = host.getResources().getDimensionPixelSize(R.dimen.luma_touch_target);
        int width = host.getResources().getConfiguration().screenWidthDp;
        if (width < 420) actions.getLayoutParams().width = width < 355 ? 3 * touch : 4 * touch;
    }

    void page(int title) {
        requests.cancel();
        sheet.page(title);
    }

    private void menu() {
        page(R.string.ai_menu);
        sheet.action(R.string.ai_summary, history::summaries);
        sheet.action(R.string.ai_ask, () -> history.ask(state.question));
        sheet.action(R.string.ai_write, writing::menu);
        sheet.action(R.string.ai_settings, settings::open);
    }

    void snapshot(String token, long count) {
        state.snapshot(token, count);
        TextView banner = host.findViewById(R.id.chatAiUnread);
        if (state.unreadToken == null || state.unread < 3) return;
        banner.setVisibility(View.VISIBLE);
        banner.setText(QuantityText.format(host.getResources(), R.plurals.ai_banner, state.unread));
        banner.setOnClickListener(v -> history.unread());
    }

    void dismissBanner() {
        host.findViewById(R.id.chatAiUnread).setVisibility(View.GONE);
        state.unread = 0;
    }

    void toast(int message) { Toast.makeText(host, message, Toast.LENGTH_LONG).show(); }

    boolean context() {
        if (settings.context()) return true;
        page(R.string.ai_settings);
        sheet.text(host.getString(R.string.ai_consent));
        sheet.action(R.string.ai_settings, settings::open);
        return false;
    }

    void fetch(int title, String endpoint, String method, Map<String, ?> args, Runnable retry,
               Consumer<JSONObject> done) {
        sheet.loading(title);
        requests.send(endpoint, method, args, (json, error) -> {
            if (error != null) {
                int message = ChatAiRequests.message(error);
                if (title == R.string.ai_replies && message == R.string.ai_empty) {
                    error(title, R.string.ai_reply_excluded, null);
                } else {
                    error(title, message, retry);
                }
            } else {
                done.accept(json);
            }
        });
    }

    void error(int title, int message, Runnable retry) {
        page(title);
        sheet.text(host.getString(message));
        if (message == R.string.ai_consent || message == R.string.ai_language_error) {
            sheet.action(R.string.ai_settings, settings::open);
        }
        if (retry != null) sheet.action(R.string.chat_retry, retry);
    }

    void received(List<JSONObject> data) {
        if (!host.foreground || host.sessionIdentity() == null) return;
        long previous = state.newest;
        for (JSONObject message : data) {
            state.receive(ChatData.id(message, "messageId"), message.optString("type"),
                    !message.isNull("forwardedFrom"));
        }
        if (state.newest > previous) writing.invalidateReplies();
    }

    void safety(MessageRow row, boolean semantic) {
        if (semantic && !context()) return;
        fetch(R.string.ai_safety, "/messages/" + row.id + "/ai/safety-check", "POST",
                Map.of("useAi", semantic, "language", settings.displayLanguage()), () -> safety(row, semantic), result -> {
            if (adapter.message(row.id) == null) { error(R.string.ai_safety, R.string.ai_changed, null); return; }
            page(R.string.ai_safety);
            int risk;
            switch (result.optString("riskLevel")) {
                case "HIGH": risk = R.string.ai_high; break;
                case "MEDIUM": risk = R.string.ai_medium; break;
                case "LOW": risk = R.string.ai_low; break;
                default: risk = R.string.ai_unknown;
            }
            sheet.label(risk);
            boolean local = !"HYBRID".equals(result.optString("analysisMode"));
            sheet.text(host.getString(local ? R.string.ai_local : R.string.ai_hybrid));
            sheet.text(result.optString("explanation"));
            list(R.string.ai_signals, result.optJSONArray("signals"));
            list(R.string.ai_advice, result.optJSONArray("recommendations"));
            if (local && !semantic) sheet.action(R.string.ai_check_semantic, () -> safety(row, true));
            if (!row.own && row.senderId > 0) {
                sheet.action(R.string.ai_block, () -> {
                    sheet.close();
                    host.startActivity(PublicProfileActivity.fromChat(host, row.senderId));
                });
            }
        });
    }

    private void list(int label, JSONArray texts) {
        if (texts == null || texts.length() == 0) return;
        sheet.label(label);
        for (int i = 0; i < texts.length(); i++) sheet.text(texts.optString(i));
    }

    void stopSuggestions() {
        writing.stop();
    }

    void stop() {
        requests.cancel();
        settings.stop();
        history.stop();
        sheet.close();
        stopSuggestions();
    }
}
