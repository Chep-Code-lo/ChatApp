package com.example.chatapp.chat;

import android.view.Gravity;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** One room, one session. Only REST history owns the conversation's navigation and read cursors. */
final class ChatReactions {
    private final ChatActivity host;
    private final long conversation;
    private final MessageAdapter adapter;
    private final BooleanSupplier writable;
    private final Map<Long, Change> changing = new HashMap<>();
    private final Map<Long, Page> pages = new HashMap<>();
    private AlertDialog dialog;
    private People people;

    ChatReactions(ChatActivity host, long conversation, MessageAdapter adapter, BooleanSupplier writable) {
        this.host = host;
        this.conversation = conversation;
        this.adapter = adapter;
        this.writable = writable;
    }

    private boolean active() {
        return host.foreground && host.sessionIdentity() != null && !host.isFinishing();
    }

    View choices(long id) {
        View header = host.getLayoutInflater().inflate(R.layout.chat_message_actions,
                host.findViewById(android.R.id.content), false);
        LinearLayout row = header.findViewById(R.id.chatReactionChoices);
        int size = host.getResources().getDimensionPixelSize(R.dimen.luma_touch_target);
        for (String emoji : List.of("👍", "❤️", "😂", "😮", "😢", "😡")) {
            TextView option = new TextView(host);
            option.setText(emoji);
            option.setTextSize(25);
            option.setGravity(Gravity.CENTER);
            option.setFocusable(true);
            option.setBackgroundResource(android.R.drawable.list_selector_background);
            option.setOnClickListener(view -> {
                if (!header.isAttachedToWindow()) return;
                close();
                change(id, emoji);
            });
            row.addView(option, new LinearLayout.LayoutParams(size, size, 1));
        }
        ChatMotion.stagger(row);
        return header;
    }

    void show(AlertDialog next) {
        close();
        dialog = next;
        dialog.setOnDismissListener(dismissed -> {
            if (dialog == dismissed) {
                dialog = null;
                people = null;
            }
        });
        next.show();
    }

    void close() {
        if (dialog != null) dialog.dismiss();
        dialog = null;
        people = null;
    }

    private static final class Change {
        final String emoji;
        boolean confirmed;
        Change(String emoji) { this.emoji = emoji; }
    }

    void change(long id, String emoji) {
        if (!writable.getAsBoolean() || adapter.positionOf(id) < 0 || changing.containsKey(id)) return;
        Change change = new Change(emoji);
        changing.put(id, change);
        host.runWithError(() -> {
            host.session.data.changeReaction(id, emoji);
            return id;
        }, saved -> {
            changing.remove(id);
            // 204 carries no counters. A matching event already contains the committed summary.
            if (!change.confirmed) reload(id, adapter.nextReactionVersion(), true);
        }, failure -> {
            changing.remove(id);
            if (active() && !change.confirmed) toast(error(failure, R.string.chat_reaction_failed));
        });
    }

    private void reload(long id, long version, boolean reportFailure) {
        host.run(() -> {
            JSONObject message = host.session.data.getMessage(id);
            if (ChatData.id(message, "messageId") != id || ChatData.id(message, "conversationId") != conversation
                    || message.optJSONObject("reactionSummary") == null) throw new IOException("Wrong message");
            return message;
        }, message -> adapter.updateReactions(message, version), () -> {
            if (active() && reportFailure) toast(R.string.chat_reaction_sync_failed);
        });
    }

    private void toast(int label) {
        Toast.makeText(host, label, Toast.LENGTH_SHORT).show();
    }

    private static int error(Exception failure, int fallback) {
        switch (ChatActivity.httpStatus(failure)) {
            case 403: return R.string.chat_permission_denied;
            case 404: return R.string.chat_search_message_missing;
            case 429: return R.string.chat_reaction_rate;
            default: return fallback;
        }
    }

    void event(JSONObject data) {
        long id = ChatData.id(data, "messageId");
        if (ChatData.id(data, "conversationId") != conversation || id == 0
                || ChatData.id(data, "userId") == 0 || data.optJSONObject("reactionSummary") == null) return;
        adapter.updateReactions(data, adapter.nextReactionVersion());
        Change pending = changing.get(id);
        if (pending != null && ChatData.id(data, "userId") == host.accountId()
                && java.util.Objects.equals(pending.emoji, data.isNull("emoji") ? null : data.optString("emoji"))) {
            pending.confirmed = true;
        }
        if (people != null && people.id == id) people.invalidate();
    }

    // A reconnect's normal "after" sync cannot contain changes on old messages.
    // Remember the exact opaque cursor pair used to obtain each visible history page.
    private static final class Page {
        final String before, after;
        boolean dirty, loading;
        final Set<Long> ids = new HashSet<>();
        Page(String before, String after) {
            this.before = before;
            this.after = after;
        }
    }

    void remember(List<JSONObject> messages, String before, String after, long version) {
        Page page = new Page(before, after);
        for (JSONObject item : messages) {
            long id = ChatData.id(item, "messageId");
            page.ids.add(id);
            pages.put(id, page);
            adapter.updateReactions(item, version);
        }
    }

    void reconnect(RecyclerView list) {
        for (Page page : pages.values()) page.dirty = true;
        visible(list);
        if (people != null) people.invalidate();
    }

    void visible(RecyclerView list) {
        LinearLayoutManager layout = (LinearLayoutManager) list.getLayoutManager();
        if (!active() || layout == null) return;
        Set<Page> visible = new HashSet<>();
        int last = layout.findLastVisibleItemPosition();
        for (int i = layout.findFirstVisibleItemPosition(); i >= 0 && i <= last; i++) {
            long id = adapter.messageIdAt(i);
            Page page = pages.get(id);
            if (page != null && page.dirty && !page.loading) visible.add(page);
        }
        if (visible.isEmpty()) return;
        long version = adapter.nextReactionVersion();
        visible.forEach(page -> {
            page.dirty = false;
            page.loading = true;
            Set<Long> missing = new HashSet<>(page.ids);
            host.run(() -> new ChatHistoryPage(null, conversation,
                    host.session.data.getMessages(conversation, page.before, page.after), page.after != null),
                    result -> {
                        page.loading = false;
                        for (JSONObject item : result.messages) {
                            long id = ChatData.id(item, "messageId");
                            missing.remove(id);
                            if (adapter.positionOf(id) >= 0) adapter.updateReactions(item, version);
                        }
                        // New arrivals can push the oldest visible rows out of the first page.
                        if (active()) for (long id : missing) reload(id, version, false);
                        if (page.dirty) visible(list);
                    }, () -> {
                        page.loading = false;
                        page.dirty = true;
                    });
        });
    }

    void inspect(long id) {
        if (!active() || adapter.positionOf(id) < 0) return;
        People next = new People(id);
        show(next.window);
        people = next;
        next.load();
    }

    private final class People {
        final long id;
        final AlertDialog window;
        final TextView status;
        final ListView list;
        final ArrayAdapter<String> names;
        final Set<Long> users = new HashSet<>();
        final Set<String> cursors = new HashSet<>();
        String cursor;
        boolean stale;

        People(long id) {
            this.id = id;
            View view = host.getLayoutInflater().inflate(R.layout.chat_dialog_reactions, null);
            status = view.findViewById(R.id.chatReactionStatus);
            list = view.findViewById(R.id.chatReactionPeople);
            names = new ArrayAdapter<>(host, android.R.layout.simple_list_item_1);
            list.setAdapter(names);
            window = new MaterialAlertDialogBuilder(host)
                    .setTitle(R.string.chat_reactions).setView(view)
                    .setNeutralButton(R.string.chat_reaction_more, null)
                    .setNegativeButton(R.string.chat_close, null).create();
        }

        void invalidate() {
            stale = true;
            status.setVisibility(View.VISIBLE);
            status.setText(R.string.chat_reaction_changed);
            Button more = window.getButton(AlertDialog.BUTTON_NEUTRAL);
            more.setVisibility(View.VISIBLE);
            more.setText(R.string.chat_refresh);
            more.setEnabled(true);
            more.setOnClickListener(view -> inspect(id));
        }

        void load() {
            Button more = window.getButton(AlertDialog.BUTTON_NEUTRAL);
            more.setEnabled(false);
            more.setOnClickListener(view -> load());
            status.setVisibility(View.VISIBLE);
            status.setText(R.string.chat_reaction_loading);
            String requested = cursor;
            host.runWhile(() -> !stale && people == this && window.isShowing() && active(),
                    () -> host.session.data.getReactions(id, requested), page -> {
                        try {
                            append(page);
                            status.setVisibility(names.isEmpty() ? View.VISIBLE : View.GONE);
                            status.setText(R.string.chat_reaction_empty);
                            list.setVisibility(names.isEmpty() ? View.GONE : View.VISIBLE);
                            more.setVisibility(cursor == null ? View.GONE : View.VISIBLE);
                            more.setText(R.string.chat_reaction_more);
                            more.setEnabled(true);
                        } catch (JSONException malformed) {
                            failed(more, malformed);
                        }
                    }, failure -> failed(more, failure));
        }

        void failed(Button more, Exception failure) {
            if (ChatActivity.httpStatus(failure) == 403 || ChatActivity.httpStatus(failure) == 404) {
                names.clear();
                list.setVisibility(View.GONE);
                more.setVisibility(View.GONE);
            }
            status.setText(error(failure, R.string.chat_reaction_read_failed));
            more.setText(R.string.chat_retry);
            more.setEnabled(true);
        }

        void append(JSONObject page) throws JSONException {
            if (page == null) throw new JSONException("Missing reactions");
            String next = ChatData.cursor(page);
            JSONArray items = page.getJSONArray("items");
            if (page.getBoolean("hasMore") != (next != null)
                    || next != null && (items.length() == 0 || cursors.contains(next))) {
                throw new JSONException("Invalid reaction cursor");
            }
            List<String> added = new ArrayList<>();
            Set<Long> seen = new HashSet<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                long user = ChatData.id(item, "userId");
                String name = item.optString("displayName", "");
                String emoji = item.optString("emoji", "");
                if (user == 0 || name.isBlank() || emoji.isBlank()) throw new JSONException("Invalid reaction");
                if (users.contains(user) || !seen.add(user)) continue;
                if (user == host.accountId()) name = host.getString(R.string.chat_reaction_self, name);
                added.add(host.getString(R.string.chat_reaction_person, emoji, name));
            }
            users.addAll(seen);
            if (next != null) cursors.add(next);
            names.addAll(added);
            cursor = next;
        }
    }
}
