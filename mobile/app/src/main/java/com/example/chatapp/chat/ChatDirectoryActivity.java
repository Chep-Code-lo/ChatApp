package com.example.chatapp.chat;

import android.view.View;
import android.widget.TextView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.example.chatapp.chat.ChatDirectoryQuery.Source;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import org.json.JSONObject;

abstract class ChatDirectoryActivity extends ChatActivity {
    private final LinkedHashMap<String, ConversationRow> rows = new LinkedHashMap<>();
    private ChatDirectoryQuery query = new ChatDirectoryQuery("");
    private boolean pending;
    private final Runnable submitSearch = () -> {
        pending = false;
        loadRows(true);
    };
    private boolean fetching;
    private RecyclerView list;
    private TextView count;
    private View empty;
    private int countLabel;
    private ConversationAdapter conversationAdapter;

    final void showDirectory(int layout, int title, int countLabel) {
        this.countLabel = countLabel;
        setContentView(layout);
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
        ((TextView) findViewById(R.id.toolbarTitle)).setText(title);
        list = findViewById(R.id.chatSearchList);
        count = findViewById(R.id.chatSearchCount);
        empty = findViewById(R.id.chatSearchEmpty);
        conversationAdapter = new ConversationAdapter(this::openRow);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(conversationAdapter);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(RecyclerView view, int dx, int dy) {
                if (dy > 0 && !view.canScrollVertically(1)) {
                    loadRows(false);
                }
            }
        });
        loadRows(true);
    }


    final void searchFor(String value, boolean immediate) {
        if (query.keyword.equals(value.strip()) && (!immediate || fetching)) {
            return;
        }
        generation++;
        query.cancel();
        query = new ChatDirectoryQuery(value);
        fetching = false;
        main.removeCallbacks(submitSearch);
        pending = false;
        rows.clear();
        conversationAdapter.submitList(null);
        empty.setVisibility(View.GONE);
        try {
            ChatData.normalizeKeyword(query.keyword, false);
        } catch (IllegalArgumentException invalid) {
            count.setText(R.string.chat_search_length);
            return;
        }
        count.setText(R.string.chat_loading);
        if (immediate || query.keyword.isEmpty()) {
            loadRows(true);
        } else {
            pending = true;
            main.postDelayed(submitSearch, 300);
        }
    }

    @Override
    protected void onDestroy() {
        query.cancel();
        super.onDestroy();
    }

    @Override
    protected final void refresh() {
        if (!fetching && query.keyword.isEmpty() && !list.canScrollVertically(-1)) {
            loadRows(true);
        }
    }

    @Override
    protected final void onConversationChanged(long conversationId) {
        refresh();
    }

    private void loadRows(boolean reset) {
        if (pending || fetching || (!reset && !query.hasMore())) {
            return;
        }
        fetching = true;
        if (reset && rows.isEmpty()) {
            count.setText(R.string.chat_loading);
        }
        ChatDirectoryQuery request = query;
        run(() -> {
            String q = ChatData.parameter("q", request.keyword);
            EnumMap<Source, JSONObject> pages = new EnumMap<>(Source.class);
            if (request.shouldFetch(Source.CONVERSATIONS, reset)) {
                pages.put(Source.CONVERSATIONS, session.data.get("/conversations" + PAGE + q
                        + ChatData.parameter("before", request.cursor(Source.CONVERSATIONS, reset))));
            }
            if (request.shouldFetch(Source.USERS, reset)) {
                pages.put(Source.USERS, session.data.get("/users" + PAGE + q
                        + ChatData.parameter("after", request.cursor(Source.USERS, reset))));
            }
            if (request.shouldFetch(Source.MESSAGES, reset)) {
                pages.put(Source.MESSAGES, session.data.get("/messages/search" + PAGE + q
                        + ChatData.parameter("before", request.cursor(Source.MESSAGES, reset))));
            }
            return pages;
        }, pages -> {
            fetching = false;
            if (reset && !rows.isEmpty() && list.canScrollVertically(-1)) {
                if (!list.canScrollVertically(1)) {
                    loadRows(false);
                }
                return;
            }
            if (reset) {
                rows.clear();
            }
            pages.forEach((source, page) -> {
                request.advance(source, ChatData.cursor(page), reset);
                for (JSONObject item : items(page)) {
                    addRow(source, item);
                }
            });
            conversationAdapter.submitList(List.copyOf(rows.values()));
            count.setText(getString(countLabel, rows.size()));
            empty.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
        }, () -> {
            fetching = false;
            count.setText(R.string.chat_search_failed);
        });
    }

    private void addRow(Source source, JSONObject item) {
        long id = item.optLong(source == Source.USERS ? "userId" : "conversationId");
        long anchor = source == Source.MESSAGES ? item.optLong("messageId") : 0;
        if (id <= 0 || (source == Source.MESSAGES && anchor <= 0)) {
            return;
        }
        JSONObject person = item;
        JSONObject last = null;
        String title = "";
        if (source == Source.CONVERSATIONS) {
            title = item.isNull("name") ? "" : item.optString("name");
            person = item.optJSONObject("peer");
            last = item.optJSONObject("lastMessage");
        } else if (source == Source.MESSAGES) {
            person = item.optJSONObject("sender");
            last = item;
        }
        if (title.isBlank() && person != null && !person.isNull("displayName")) {
            title = person.optString("displayName");
        }
        ConversationRow row = new ConversationRow(source, id, anchor, title,
                last == null ? "" : preview(last),
                last == null ? "" : time(last.optString("createdAt")), item.optLong("unreadCount"));
        rows.put(row.key, row);
    }

    private void openRow(ConversationRow row) {
        if (row.source == Source.USERS) {
            run(() -> session.data.post("/conversations", ChatData.object("peerId", row.id)),
                    opened -> openConversation(opened.optLong("conversationId"), 0), this::loadError);
        } else {
            openConversation(row.id, row.anchor);
        }
    }

    private void openConversation(long id, long anchor) {
        startActivity(ChatConversationActivity.intent(this, id, anchor));
    }

    private String preview(JSONObject message) {
        String field = message.has("text") ? "text" : "originalText";
        if (!message.isNull(field) && !message.optString(field).isBlank()) {
            return message.optString(field);
        }
        switch (message.optString("type")) {
            case "VOICE": return getString(R.string.chat_voice_message);
            case "IMAGE": return getString(R.string.chat_image);
            case "VIDEO": return getString(R.string.chat_video);
            case "FILE": return getString(R.string.chat_file);
            default: return "";
        }
    }
}
