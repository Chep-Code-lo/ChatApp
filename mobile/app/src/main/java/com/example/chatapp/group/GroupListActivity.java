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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONObject;

public class GroupListActivity extends GroupActivity {
    @Override GroupEventRouter.Screen eventScreen() {
        return GroupEventRouter.Screen.GROUPS;
    }

    private final List<JSONObject> groups = new ArrayList<>();
    private final List<JSONObject> visible = new ArrayList<>();
    private final Cards cards = new Cards();
    private TextView count, empty;
    private EditText search;
    private boolean loading, loaded;
    private boolean joining;
    private long joinAfter;
    private AlertDialog joinDialog;

    @Override protected void showInitialScreen(Bundle state) {
        screen(R.layout.group_activity_list, R.string.group_ui_toolbar);
        count = findViewById(R.id.groupListCount);
        empty = findViewById(R.id.groupListEmpty);
        search = findViewById(R.id.groupListSearchInput);
        RecyclerView list = findViewById(R.id.groupListRecycler);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(cards);
        findViewById(R.id.groupJoinButton).setOnClickListener(view -> {
            if (joining || (joinDialog != null && joinDialog.isShowing())) return;
            long wait = joinAfter - SystemClock.elapsedRealtime();
            if (wait > 0) {
                Toast.makeText(this, getString(R.string.group_invite_wait, (wait + 999) / 1000), Toast.LENGTH_LONG).show();
                return;
            }
            joinDialog = InviteDialogs.input(this, false, this::join);
        });
        findViewById(R.id.groupRequestsButton).setOnClickListener(view ->
                startActivity(new Intent(this, GroupFriendRequestsActivity.class)));
        findViewById(R.id.groupCreateButton).setOnClickListener(view ->
                startActivity(new Intent(this, GroupCreateActivity.class)));
        findViewById(R.id.groupAddFriendButton).setOnClickListener(view ->
                startActivity(new Intent(this, GroupAddFriendActivity.class)));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable text) { if (loaded) filter(); }
        });
    }

    @Override protected void onStop() {
        if (joinDialog != null) joinDialog.dismiss();
        joinDialog = null;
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
        if (loading) return;
        loading = true;
        loaded = false;
        visible.clear();
        cards.notifyDataSetChanged();
        count.setText("");
        empty.setOnClickListener(null);
        empty.setText(R.string.group_ui_loading);
        empty.setVisibility(View.VISIBLE);
        run(() -> {
            Map<Long, JSONObject> byId = new LinkedHashMap<>();
            for (JSONObject row : pages("/conversations")) {
                if (!"GROUP".equals(row.optString("type"))) continue;
                long id = row.getLong("conversationId");
                if (id > 0 && !row.isNull("name") && !row.getString("name").isBlank()) {
                    byId.put(id, row);
                }
            }
            return byId.values();
        }, rows -> {
            loading = false;
            loaded = true;
            groups.clear();
            groups.addAll(rows);
            filter();
        }, () -> {
            loading = false;
            empty.setText(R.string.group_ui_contacts_failed);
            empty.setOnClickListener(view -> refresh());
        });
    }

    private void filter() {
        String term = search.getText().toString().strip().toLowerCase(Locale.ROOT);
        visible.clear();
        for (JSONObject row : groups) {
            if (row.optString("name").toLowerCase(Locale.ROOT).contains(term)) visible.add(row);
        }
        cards.notifyDataSetChanged();
        count.setText(getString(R.string.group_ui_group_count, visible.size()));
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
            bindAvatar(holder.itemView.findViewById(R.id.groupCardAvatar),
                    holder.title.getText().toString(), row.optLong("avatarFileId"));
            holder.preview.setText(preview(row.optJSONObject("lastMessage")));
            long unread = row.optLong("unreadCount");
            holder.unread.setVisibility(unread > 0 ? View.VISIBLE : View.GONE);
            holder.unread.setText(unread > 99 ? getString(R.string.unread_over_limit) : Long.toString(unread));
            holder.unread.setContentDescription(getString(R.string.group_ui_unread_count, unread));
            holder.chat.setOnClickListener(view -> startActivity(GroupConversationActivity.intent(GroupListActivity.this, id)));
            holder.detail.setOnClickListener(view -> startActivity(new Intent(GroupListActivity.this,
                    GroupDetailActivity.class).putExtra(CHAT_ID, Long.toString(id))));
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
