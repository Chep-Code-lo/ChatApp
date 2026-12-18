package com.example.chatapp.chat;

import android.content.Intent;
import android.view.View;
import android.widget.TextView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.example.chatapp.chat.ChatDirectoryQuery.Source;
import com.example.chatapp.group.GroupConversationActivity;
import java.util.EnumMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.json.JSONObject;

abstract class ChatDirectoryActivity extends ChatActivity {
    private final EnumMap<Source, Boolean> failed = new EnumMap<>(Source.class);
    private ChatDirectoryQuery query = new ChatDirectoryQuery("");
    private boolean pending;
    private final Runnable submitSearch = () -> {
        pending = false;
        loadRows(true);
    };
    private int loading;
    private boolean morePending;
    private long openedId;
    private RecyclerView list;
    private TextView count;
    private View empty;
    private int countLabel;
    private ConversationAdapter conversationAdapter;
    private volatile Object opening;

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
                    if (loading != 0) morePending = true;
                    else loadRows(false);
                }
            }
        });
        loadRows(true);
    }

    final void searchFor(String value, boolean immediate) {
        if (query.keyword.equals(value.strip()) && (!immediate || loading != 0)) {
            return;
        }
        generation++;
        opening = null;
        query.cancel();
        query = new ChatDirectoryQuery(value);
        loading = 0;
        morePending = false;
        failed.clear();
        count.setOnClickListener(null);
        main.removeCallbacks(submitSearch);
        pending = false;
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
    protected void onStop() {
        opening = null;
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        query.cancel();
        super.onDestroy();
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (foreground && openedId != 0) {
            long id = openedId;
            openedId = 0;
            onConversationChanged(id);
        }
    }

    @Override
    protected final void refresh() {
        if (loading == 0 && query.keyword.isEmpty() && !list.canScrollVertically(-1)) {
            loadRows(true);
        }
    }

    @Override
    protected final void onConversationChanged(long id) {
        if (query.keyword.isEmpty() && !list.canScrollVertically(-1) && loading == 0) {
            loadRows(true);
            return;
        }
        // Preserve the active filter, scroll position and all three pagination cursors.
        ChatDirectoryQuery owner = query;
        if (!owner.containsConversation(id)) return;
        runWhile(() -> owner == query && foreground, () -> {
            try {
                JSONObject detail = session.data.getConversation(id);
                ConversationRow row = ChatDirectoryPage.conversation(detail, this::messagePreview);
                if (row.id != id) throw new IllegalStateException("Mismatched conversation");
                return row;
            } catch (ChatData.ApiError error) {
                if (error.status == 403 || error.status == 404) return null;
                throw error;
            }
        }, row -> {
            owner.updateConversation(id, row);
            renderRows();
        }, this::loadError);
    }

    private void loadRows(boolean reset) {
        if (pending || loading != 0) return;
        ChatDirectoryQuery request = query;
        for (Source source : Source.values()) {
            if (!reset && failed.containsKey(source)) continue;
            if (!request.shouldFetch(source, reset)) continue;
            loadPage(source, reset);
        }
    }

    private void loadPage(Source source, boolean reset) {
        ChatDirectoryQuery request = query;
        String cursor = request.cursor(source, reset);
        if (loading++ == 0) {
            count.setOnClickListener(null);
            if (conversationAdapter.getItemCount() == 0) count.setText(R.string.chat_loading);
        }
        run(() -> {
            if (request.cancelled()) throw new CancellationException();
            JSONObject page = fetchPage(source, request.keyword, cursor);
            return new ChatDirectoryPage(source, page, this::messagePreview);
        }, page -> {
            failed.remove(source);
            // Do not replace pages if the user scrolled away during a refresh.
            if (!(reset && request.keyword.isEmpty() && list.canScrollVertically(-1))) {
                request.apply(source, reset, page.rows, page.next);
            }
            finishPage();
        }, () -> {
            failed.put(source, reset);
            finishPage();
        });
    }

    private JSONObject fetchPage(Source source, String keyword, String cursor) throws Exception {
        if (source == Source.CONVERSATIONS) {
            return session.data.getConversations(keyword, cursor);
        }
        String q = ChatData.parameter("q", keyword);
        if (source == Source.USERS) {
            return session.data.get("/users" + PAGE + q + ChatData.parameter("after", cursor));
        }
        return session.data.get("/messages/search" + PAGE + q + ChatData.parameter("before", cursor));
    }

    private void finishPage() {
        loading--;
        renderRows();
        if (loading != 0) return;
        if (!failed.isEmpty()) {
            count.setOnClickListener(view -> failed.forEach(this::loadPage));
        }
        if (morePending) {
            morePending = false;
            if (foreground && query.hasMore() && !list.canScrollVertically(1)) loadRows(false);
        }
    }

    private void renderRows() {
        List<ConversationRow> rows = query.snapshot();
        conversationAdapter.submitList(rows);
        if (!failed.isEmpty()) {
            count.setText(query.keyword.isEmpty() ? R.string.chat_load_failed : R.string.chat_search_failed);
        } else {
            count.setText(getString(countLabel, rows.size()));
        }
        empty.setVisibility(rows.isEmpty() && loading == 0 && failed.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private void openRow(ConversationRow row) {
        if (!foreground || opening != null) return;
        long user = accountId();
        if (row.id <= 0 || (row.source == Source.USERS && row.id == user)) {
            loadError();
            return;
        }

        Object request = new Object();
        opening = request;
        if (row.source != Source.USERS) {
            openConversation(row.id, row.anchor, row.type);
            return;
        }

        runWhile(() -> foreground && opening == request, () -> {
            // A search change or onStop may have invalidated this queued POST.
            if (opening != request) throw new CancellationException();
            JSONObject detail = session.data.openDirectConversation(row.id);
            return ChatData.directConversationId(detail, user, row.id);
        }, id -> openConversation(id, 0, ConversationRow.Type.DIRECT), () -> {
            opening = null;
            loadError();
        });
    }

    private void openConversation(long id, long anchor, ConversationRow.Type type) {
        openedId = id;
        if (type == ConversationRow.Type.GROUP) {
            // GroupActivity.groupId reads the decimal chat_id extra.
            startActivity(new Intent(this, GroupConversationActivity.class)
                    .putExtra("chat_id", Long.toString(id)));
        } else {
            startActivity(ChatConversationActivity.intent(this, id, anchor));
        }
    }
}
