package com.example.chatapp.group;

import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.Lifecycle;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.example.chatapp.core.utils.FilteredRows;
import com.example.chatapp.core.utils.QuantityText;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONObject;

public class GroupListActivity extends GroupActivity {
    @Override GroupEventRouter.Screen eventScreen() {
        return GroupEventRouter.Screen.GROUPS;
    }

    private final Map<Long, JSONObject> groups = new LinkedHashMap<>();
    private List<JSONObject> visible = List.of();
    private final Cards cards = new Cards();
    private TextView count, empty;
    private EditText search;
    private int queryVersion;
    private String next;
    private boolean loading;
    private final Runnable searchAgain = this::refresh;
    private boolean joining;
    private long joinAfter;
    private AlertDialog joinDialog;

    @Override protected void showInitialScreen(Bundle state) {
        screen(R.layout.group_activity_list, R.string.common_groups);
        count = findViewById(R.id.groupListCount);
        empty = findViewById(R.id.groupListEmpty);
        search = findViewById(R.id.groupListSearchInput);
        RecyclerView list = findViewById(R.id.groupListRecycler);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(cards);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView view, int dx, int dy) {
                if (dy >= 0 && next != null && !loading && !view.canScrollVertically(1)) loadPage(next);
            }
        });
        findViewById(R.id.groupJoinButton).setOnClickListener(view -> {
            if (joining || (joinDialog != null && joinDialog.isShowing())) return;
            long wait = joinAfter - SystemClock.elapsedRealtime();
            if (wait > 0) {
                Toast.makeText(this, QuantityText.format(getResources(), R.plurals.group_invite_wait, (wait + 999) / 1000), Toast.LENGTH_LONG).show();
                return;
            }
            joinDialog = InviteDialogs.input(this, false, this::join);
        });
        findViewById(R.id.groupCreateButton).setOnClickListener(view ->
                startActivity(new Intent(this, GroupCreateActivity.class)));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) {
                queryVersion++;
                next = null;
                search.removeCallbacks(searchAgain);
                search.postDelayed(searchAgain, 300);
            }
        });
    }

    @Override protected void onStop() {
        if (joinDialog != null) joinDialog.dismiss();
        joinDialog = null;
        search.removeCallbacks(searchAgain);
        super.onStop();
    }

    private void join(String token) {
        if (joining || !GroupInvite.validToken(token)) return;
        joining = true;
        View button = findViewById(R.id.groupJoinButton);
        button.setEnabled(false);
        long me = accountId();
        runWithError(() -> {
            JSONObject detail = post("/groups/join", new JSONObject().put("inviteToken", token));
            long id = GroupInvite.joinedId(detail, me);
            if (id <= 0) throw new IllegalStateException("Invalid group membership");
            return id;
        }, id -> {
            joining = false;
            button.setEnabled(true);
            if (getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) {
                startActivity(GroupConversationActivity.intent(this, id));
            } else refresh();
        }, failure -> {
            joining = false;
            button.setEnabled(true);
            int message;
            switch (httpStatus(failure)) {
                case 400: message = R.string.group_invite_invalid; break;
                case 403: message = R.string.group_invite_join_denied; break;
                case 404: message = R.string.group_invite_expired; break;
                case 409: message = memberError(failure); break;
                case 429:
                    joinAfter = SystemClock.elapsedRealtime() + 1000L * retryAfterSeconds(failure);
                    message = R.string.group_invite_retry;
                    break;
                default:
                    message = R.string.group_invite_uncertain;
                    refresh();
            }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        });
    }

    @Override protected void refresh() {
        search.removeCallbacks(searchAgain);
        queryVersion++;
        next = null;
        groups.clear();
        showRows(List.of());
        count.setText("");
        empty.setText(R.string.group_ui_loading);
        empty.setVisibility(View.VISIBLE);
        loadPage(null);
    }

    private void loadPage(String cursor) {
        int version = queryVersion;
        loading = true;
        empty.setOnClickListener(null);
        String term = search.getText().toString().strip();
        String path = "/conversations?type=GROUP&limit=50"
                + (term.isEmpty() ? "" : "&keyword=" + android.net.Uri.encode(term))
                + (cursor == null ? "" : "&cursor=" + android.net.Uri.encode(cursor));
        run(() -> get(path), page -> {
            if (version != queryVersion) return;
            loading = false;
            next = page.optString("nextCursor", null);
            if (next != null && (next.isBlank() || next.equals(cursor))) next = null;
            org.json.JSONArray items = page.optJSONArray("items");
            for (int i = 0; items != null && i < items.length(); i++) {
                JSONObject row = items.optJSONObject(i);
                if (row != null && "GROUP".equals(row.optString("type")) && row.optLong("conversationId") > 0)
                    groups.put(row.optLong("conversationId"), row);
            }
            renderPage();
        }, () -> {
            if (version != queryVersion) return;
            loading = false;
            next = null;
            empty.setVisibility(View.VISIBLE);
            empty.setText(R.string.group_ui_contacts_failed);
            empty.setOnClickListener(view -> loadPage(cursor));
        });
    }

    private void showRows(List<JSONObject> rows) {
        List<JSONObject> previous = visible;
        visible = rows;
        FilteredRows.dispatch(cards, previous, rows);
    }

    private void renderPage() {
        String term = search.getText().toString().strip();
        showRows(List.copyOf(groups.values()));
        count.setText(QuantityText.format(getResources(), R.plurals.group_ui_group_count, visible.size()));
        empty.setText(term.isEmpty() ? R.string.group_ui_empty_groups : R.string.group_ui_no_results);
        empty.setVisibility(visible.isEmpty() ? View.VISIBLE : View.GONE);
    }

    private String preview(JSONObject last) {
        if (last == null) return getString(R.string.group_ui_first_message);
        String text = messagePreview(last);
        JSONObject sender = last.optJSONObject("sender");
        if (sender == null || sender.isNull("displayName") || text.isBlank()) return text;
        return getString(R.string.group_ui_last_message, sender.optString("displayName"), text);
    }

    private final class Cards extends RecyclerView.Adapter<Card> {
        @NonNull @Override public Card onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Card(LayoutInflater.from(parent.getContext()).inflate(R.layout.group_item_card, parent, false));
        }

        @Override public void onBindViewHolder(@NonNull Card holder, int position) {
            JSONObject row = visible.get(position);
            long id = row.optLong("conversationId");
            holder.title.setText(row.optString("name"));
            bindGroupAvatar(holder.itemView.findViewById(R.id.groupCardAvatar),
                    holder.title.getText().toString(), row.optLong("avatarFileId"), id);
            holder.preview.setText(preview(row.optJSONObject("lastMessage")));
            long unread = row.optLong("unreadCount");
            holder.unread.setVisibility(unread > 0 ? View.VISIBLE : View.GONE);
            holder.unread.setText(unread > 99 ? getString(R.string.unread_over_limit) : Long.toString(unread));
            holder.unread.setContentDescription(QuantityText.format(getResources(), R.plurals.group_ui_unread_count, unread));
            holder.chat.setOnClickListener(view -> startActivity(GroupConversationActivity.intent(GroupListActivity.this, id)));
            holder.detail.setOnClickListener(view -> startActivity(GroupDetailActivity.intent(GroupListActivity.this, id)));
        }

        @Override public int getItemCount() { return visible.size(); }
    }

    private static final class Card extends RecyclerView.ViewHolder {
        final TextView title, preview, unread;
        final View chat, detail;

        Card(View row) {
            super(row);
            title = row.findViewById(R.id.groupCardName);
            preview = row.findViewById(R.id.groupCardPreview);
            unread = row.findViewById(R.id.groupCardUnread);
            chat = row.findViewById(R.id.groupOpenConversationButton);
            detail = row.findViewById(R.id.groupOpenDetailButton);
        }
    }
}
