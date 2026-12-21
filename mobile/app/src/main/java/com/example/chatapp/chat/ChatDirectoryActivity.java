package com.example.chatapp.chat;

import android.view.View;
import android.widget.TextView;
import android.widget.Toast;
import androidx.core.view.OneShotPreDrawListener;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.example.chatapp.core.utils.FriendPhone;
import com.example.chatapp.core.utils.QuantityText;
import com.example.chatapp.chat.ChatDirectoryQuery.Source;
import com.example.chatapp.group.GroupConversationActivity;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.CancellationException;
import org.json.JSONException;
import org.json.JSONObject;

abstract class ChatDirectoryActivity extends ChatActivity {
    private static final int MAX_REFRESH_PAGES = 3;
    private final LinkedHashSet<String> refreshPages = new LinkedHashSet<>();
    private final Runnable reconcileDirectory = this::refreshDirectory;
    private boolean returning;
    private boolean revealedRows;
    private boolean refreshTop;
    private static final long DEBOUNCE_MS = 300;
    private boolean failed, retryFirst;
    private boolean searchScreen;
    private Source source;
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

    final void showDirectory(int layout, int title, int countLabel, Source source) {
        this.source = source;
        this.countLabel = countLabel;
        setContentView(layout);
        bindScreenInsets();
        setTitle(title);
        if (findViewById(R.id.backButton) != null) {
            findViewById(R.id.backButton).setOnClickListener(view -> finish());
            ((TextView) findViewById(R.id.toolbarTitle)).setText(title);
        }
        list = findViewById(R.id.chatSearchList);
        count = findViewById(R.id.chatSearchCount);
        empty = findViewById(R.id.chatSearchEmpty);
        conversationAdapter = new ConversationAdapter(this, this::openRow,
                layout == R.layout.chat_activity_list ? this::holdRow : null);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(conversationAdapter);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(RecyclerView view, int dx, int dy) {
                if (dy < 0 && !view.canScrollVertically(-1) && refreshTop) {
                    scheduleRefresh(0);
                }
                if (dy > 0 && canPageManually() && !view.canScrollVertically(1)) {
                    if (loading != 0) morePending = true;
                    else loadRows(false);
                }
            }
        });
        searchScreen = findViewById(R.id.chatSearchInput) != null;
        if (searchScreen) {
            count.setText(source == Source.USERS ? R.string.group_ui_find_subtitle : R.string.chat_search_length);
            empty.setVisibility(View.GONE);
        } else {
            loadRows(true);
        }
    }

    final void searchFor(String value, boolean immediate) {
        if (query.keyword.equals(value.strip())) {
            if (immediate && source == Source.USERS && !FriendPhone.isComplete(query.keyword)) {
                count.setText(query.keyword.isEmpty() ? R.string.group_ui_find_subtitle : R.string.auth_phone_invalid);
            } else if (immediate && pending) {
                main.removeCallbacks(submitSearch);
                submitSearch.run();
            } else if (immediate && failed) {
                loadRows(retryFirst);
            }
            return;
        }
        generation++;
        cancelRefresh();
        refreshTop = false;
        opening = null;
        query.cancel();
        query = new ChatDirectoryQuery(value);
        loading = 0;
        morePending = false;
        failed = false;
        count.setOnClickListener(null);
        main.removeCallbacks(submitSearch);
        pending = false;
        conversationAdapter.submitList(null);
        empty.setVisibility(View.GONE);
        if (source == Source.USERS && !FriendPhone.isComplete(query.keyword)) {
            query.cancel();
            count.setText(immediate && !query.keyword.isEmpty()
                    ? R.string.auth_phone_invalid : R.string.group_ui_find_subtitle);
            return;
        }
        try {
            ChatData.normalizeKeyword(query.keyword, true);
        } catch (IllegalArgumentException invalid) {
            query.cancel();
            count.setText(R.string.chat_search_length);
            return;
        }
        count.setText(R.string.chat_searching);
        if (immediate) {
            loadRows(true);
        } else {
            pending = true;
            main.postDelayed(submitSearch, DEBOUNCE_MS);
        }
    }

    @Override
    protected void onStop() {
        opening = null;
        returning = true;
        main.removeCallbacks(submitSearch);
        cancelRefresh();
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
        if (foreground && returning) {
            returning = false;
            if (pending) {
                main.postDelayed(submitSearch, DEBOUNCE_MS);
                return;
            }
            if (openedId != 0 && query.containsConversation(openedId)
                    && (!query.keyword.isEmpty() || list.canScrollVertically(-1))) {
                verifyConversation(openedId);
            }
            scheduleRefresh(openedId);
            openedId = 0;
        }
    }

    // A moved or removed row may be missing from both the first and the visible page.
    // Only a membership check can distinguish the two when keeping the current window.
    private void verifyConversation(long id) {
        ChatDirectoryQuery owner = query;
        runWhile(() -> foreground && query == owner, () -> {
            try {
                ConversationRow row = ChatDirectoryPage.conversation(
                        session.data.getConversation(id), this::directoryPreview);
                if (row.id != id) throw new JSONException("Mismatched conversation");
                return row;
            } catch (ChatData.ApiError failure) {
                if (failure.status == 403 || failure.status == 404) return null;
                throw failure;
            }
        }, row -> {
            if (row == null) owner.updateConversation(id, null);
            else owner.applySummary(row);
            renderRows();
        }, this::loadError);
    }

    @Override
    void refreshCallHistory() {
        scheduleRefresh(0);
    }

    private String directoryPreview(JSONObject item) {
        if (item.isNull("endedAt")) return messagePreview(item);
        String status = item.optString("status");
        if ("CANCELLED".equals(status) && ChatData.id(item, "callerId") != accountId()) status = "MISSED";
        int label = "VIDEO".equals(item.optString("media")) ? R.string.chat_video_call : R.string.media_voice_call;
        return getString(R.string.media_item_metadata, getString(label),
                getString(ChatCallController.switchCallStatus(status)));
    }

    @Override
    protected final void refresh() {
        scheduleRefresh(0);
    }

    @Override
    protected final void onConversationChanged(long id) {
        scheduleRefresh(id);
    }

    @Override
    protected void onChatEvent(String type, JSONObject data) {
        if (!foreground || source != Source.CONVERSATIONS || data == null || type == null) return;
        long id = ChatData.id(data, "conversationId");
        if (id == 0) return;
        switch (type) {
            case "group.updated":
            case "group.member.removed":
                if ("CLOSED".equals(data.optString("status"))
                        || ("group.member.removed".equals(type) && ChatData.id(data, "userId") == accountId())) {
                    query.updateConversation(id, null);
                    // The serial worker may still be returning a page from before the removal.
                    // Apply the removal again after those reads, without fetching a closed group.
                    if (loading > 0) run(() -> id, removed -> {
                        query.updateConversation(removed, null);
                        renderRows();
                    }, this::loadError);
                    renderRows();
                } else if ("group.updated".equals(type) && query.containsConversation(id)) {
                    // A renamed row can move outside its old page.
                    verifyConversation(id);
                }
                break;
            case "conversation.read":
                if (ChatData.id(data, "userId") != accountId()) return;
                break;
            case "message.reaction.updated":
                if (!query.containsConversation(id)) return;
                break;
            case "conversation.updated":
                if (query.containsConversation(id)) {
                    try {
                        if (query.applySummary(ChatDirectoryPage.conversation(data, this::directoryPreview))) {
                            renderRows();
                        }
                    } catch (JSONException invalid) {
                        // Resolve an incomplete summary through the same bounded REST refresh.
                    }
                }
                break;
            case "message.created":
                break;
            default:
                return;
        }
        // A send can produce both message.created and conversation.updated. Always
        // replace counts with this account's snapshot instead of incrementing twice.
        scheduleRefresh(id);
    }

    private void cancelRefresh() {
        main.removeCallbacks(reconcileDirectory);
        refreshPages.clear();
    }

    private void scheduleRefresh(long id) {
        if (!foreground || source != Source.CONVERSATIONS || pending || query.cancelled()
                || (searchScreen && query.keyword.isEmpty())) return;
        if (refreshPages.isEmpty() && loading == 0) main.postDelayed(reconcileDirectory, 150);
        refreshPages.add(null); // first page, including new conversations
        if (id > 0 && refreshPages.size() < MAX_REFRESH_PAGES) refreshPages.add(query.pageStart(id));
    }

    private void refreshDirectory() {
        if (!foreground || loading != 0 || refreshPages.isEmpty()) return;
        count.setOnClickListener(null);
        // Recheck visible pages without scanning every previously loaded conversation.
        List<ConversationRow> rows = conversationAdapter.getCurrentList();
        for (int i = 0; i < list.getChildCount() && refreshPages.size() < MAX_REFRESH_PAGES; i++) {
            int position = list.getChildAdapterPosition(list.getChildAt(i));
            if (position < 0 || position >= rows.size()) continue;
            ConversationRow row = rows.get(position);
            if (row.source == Source.CONVERSATIONS) refreshPages.add(query.pageStart(row.id));
        }
        ChatDirectoryQuery owner = query;
        for (String start : refreshPages) {
            loading++;
            run(() -> readPage(owner, start), page -> {
                if (foreground) {
                    if (start == null && !list.canScrollVertically(-1)) {
                        owner.apply(Source.CONVERSATIONS, true, page.rows, page.next);
                        refreshTop = false;
                        failed = false;
                    } else if (start == null && page.next == null) {
                        owner.refreshComplete(page.rows);
                        refreshTop = true;
                        failed = false;
                    } else {
                        owner.refreshWindow(page.rows);
                        if (start == null) refreshTop = true;
                    }
                }
                finishPage();
            }, () -> {
                if (foreground) loadError();
                finishPage();
            });
        }
        refreshPages.clear();
    }

    private void loadRows(boolean reset) {
        if (pending || loading != 0 || !query.shouldFetch(source, reset)) return;
        ChatDirectoryQuery request = query;
        String cursor = request.cursor(source, reset);
        loading++;
        failed = false;
        count.setOnClickListener(null);
        if (conversationAdapter.getItemCount() == 0) {
            count.setText(searchScreen ? R.string.chat_searching : R.string.chat_loading);
        } else if (searchScreen) {
            count.setText(R.string.chat_loading_more);
        }
        runWithError(() -> readPage(request, cursor), page -> {
            request.apply(source, reset, page.rows, page.next);
            finishPage();
        }, error -> {
            if (source == Source.MESSAGES && (httpStatus(error) == 403 || httpStatus(error) == 404)) {
                Toast.makeText(this, R.string.chat_missing, Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            failed = true;
            retryFirst = reset;
            morePending = false;
            finishPage();
        });
    }

    private ChatDirectoryPage readPage(ChatDirectoryQuery request, String cursor) throws Exception {
        if (request.cancelled()) throw new CancellationException();
        try {
            return fetchPage(request, cursor);
        } finally {
            request.register(null);
        }
    }

    ChatDirectoryPage fetchPage(ChatDirectoryQuery request, String cursor) throws Exception {
        JSONObject page = session.data.getConversations(request.keyword, cursor, request::register);
        return new ChatDirectoryPage(Source.CONVERSATIONS, page, this::directoryPreview);
    }

    private void finishPage() {
        loading--;
        renderRows();
        if (loading != 0) return;
        if (!refreshPages.isEmpty()) main.postDelayed(reconcileDirectory, 150);
    }

    void holdRow(ConversationRow row) {}

    List<ConversationRow> visibleRows(List<ConversationRow> rows, boolean complete) {
        return rows;
    }

    boolean needsFilteredPage(List<ConversationRow> rows) { return false; }
    boolean canPageManually() { return true; }

    final void renderRows() {
        ChatDirectoryQuery owner = query;
        List<ConversationRow> rows = visibleRows(query.snapshot(), !query.hasMore() && !failed && loading == 0);
        // Never show a definitive empty state for an incomplete filter. Fetch one page
        // at a time, stopping when the selection is satisfied or the cursor is exhausted.
        boolean filtering = !failed && query.hasMore() && needsFilteredPage(rows);
        if (filtering && foreground && loading == 0) loadRows(false);
        conversationAdapter.submitList(rows, () -> {
            if (!revealedRows && !rows.isEmpty() && owner == query) {
                revealedRows = true;
                ChatMotion.firstRows(list);
            }
            if (loading != 0 || !morePending || query != owner) return;
            morePending = false;
            OneShotPreDrawListener.add(list, () -> {
                if (foreground && query == owner && !failed && owner.hasMore()
                        && !list.canScrollVertically(1)) loadRows(false);
            });
        });
        count.setOnClickListener(null);
        if (failed) {
            count.setText(query.keyword.isEmpty() ? R.string.chat_load_failed : R.string.chat_search_failed);
            if (loading == 0) count.setOnClickListener(view -> loadRows(retryFirst));
        } else if (searchScreen && loading == 0 && query.hasMore()) {
            count.setText(QuantityText.format(getResources(), R.plurals.chat_search_more, rows.size()));
            count.setOnClickListener(view -> loadRows(false));
        } else {
            count.setText(QuantityText.format(getResources(), countLabel, rows.size()));
        }
        if (!searchScreen) {
            boolean more = canPageManually() && query.hasMore() && !failed && loading == 0;
            count.setVisibility(failed || more || (loading > 0 && rows.isEmpty()) ? View.VISIBLE : View.GONE);
            if (more) {
                count.setText(R.string.directory_more);
                count.setOnClickListener(view -> loadRows(false));
            } else if (!failed && loading > 0) {
                count.setText(R.string.chat_loading);
            }
        }
        count.setClickable(count.hasOnClickListeners());
        empty.setVisibility(rows.isEmpty() && loading == 0 && !failed && !filtering ? View.VISIBLE : View.GONE);
    }

    void openRow(ConversationRow row) {
        if (row.source == source) openEntry(row);
    }

    final void openEntry(ConversationRow row) {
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

    final void openConversation(long id, long anchor, ConversationRow.Type type) {
        openedId = id;
        if (type == ConversationRow.Type.GROUP) {
            startActivity(GroupConversationActivity.intent(this, id, anchor));
        } else {
            startActivity(ChatConversationActivity.intent(this, id, anchor));
        }
    }
}
