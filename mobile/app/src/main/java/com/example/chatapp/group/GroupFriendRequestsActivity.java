package com.example.chatapp.group;

import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.tabs.TabLayout;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;

public final class GroupFriendRequestsActivity extends GroupActivity {
    public static final String ACTIVITY = "friend.activity";
    private final List<JSONObject> rows = new ArrayList<>();
    private final Set<String> cursors = new HashSet<>();
    private final Set<Long> ids = new HashSet<>();
    private final Requests adapter = new Requests();
    private final DateTimeFormatter time = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
            .withZone(ZoneId.systemDefault());
    private TextView status, more;
    private int tab, version;
    private String cursor;
    private boolean loading, updating;
    private AlertDialog prompt;

    @Override GroupEventRouter.Screen eventScreen() { return GroupEventRouter.Screen.REQUESTS; }

    @Override protected void showInitialScreen(Bundle state) {
        screen(R.layout.group_activity_requests, R.string.social_title);
        status = findViewById(R.id.groupRequestsStatus);
        more = findViewById(R.id.groupRequestsMore);
        RecyclerView list = findViewById(R.id.groupRequestsList);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(adapter);
        more.setOnClickListener(v -> load());
        TabLayout tabs = findViewById(R.id.groupRequestsTabs);
        tab = state != null ? state.getInt("tab") : getIntent().getBooleanExtra(ACTIVITY, false) ? 0 : 1;
        tabs.selectTab(tabs.getTabAt(tab));
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override public void onTabSelected(TabLayout.Tab selected) { tab = selected.getPosition(); refresh(); }
            @Override public void onTabReselected(TabLayout.Tab selected) { if (!loading) refresh(); }
            @Override public void onTabUnselected(TabLayout.Tab selected) {}
        });
    }

    @Override protected void onSaveInstanceState(@NonNull Bundle state) {
        state.putInt("tab", tab);
        super.onSaveInstanceState(state);
    }

    @Override protected void refresh() {
        if (prompt != null) prompt.dismiss();
        version++;
        loading = false;
        cursor = null;
        cursors.clear();
        ids.clear();
        int count = rows.size();
        rows.clear();
        adapter.notifyItemRangeRemoved(0, count);
        load();
    }

    private void load() {
        if (loading) return;
        loading = true;
        int ticket = version;
        String path = "/friend-activity?view=" + (tab == 0 ? "all" : tab == 1 ? "received" : "sent")
                + (cursor == null ? "" : "&cursor=" + Uri.encode(cursor));
        more.setVisibility(View.GONE);
        status.setVisibility(View.VISIBLE);
        status.setText(R.string.group_ui_loading);
        run(() -> get(path), page -> {
            if (ticket != version) return;
            var items = page.optJSONArray("items");
            String next = page.isNull("nextCursor") ? null : page.optString("nextCursor");
            if (items == null || (next != null && (next.isBlank() || !cursors.add(next)))) {
                failed();
                return;
            }
            loading = false;
            int start = rows.size();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                if (item == null || item.optJSONObject("otherUser") == null
                        || (item.optLong("senderId") != accountId() && item.optLong("receiverId") != accountId())
                        || item.optLong("requestId") <= 0 || !ids.add(item.optLong("requestId"))) continue;
                rows.add(item);
            }
            if (tab == 0 && start == 0 && !rows.isEmpty()) {
                getSharedPreferences("social.seen", MODE_PRIVATE).edit()
                        .putString(Long.toString(accountId()), marker(rows.get(0))).apply();
            }
            cursor = next;
            if (rows.size() > start) adapter.notifyItemRangeInserted(start, rows.size()-start);
            status.setText(tab == 0 ? R.string.social_empty : tab == 2
                    ? R.string.group_requests_no_sent : R.string.group_requests_no_received);
            status.setVisibility(rows.isEmpty() ? View.VISIBLE : View.GONE);
            more.setText(R.string.group_requests_more);
            more.setVisibility(cursor == null ? View.GONE : View.VISIBLE);
        }, () -> { if (ticket == version) failed(); });
    }

    public static String marker(JSONObject item) {
        return item.optString("requestId") + "/" + item.optString("status") + "/" + item.optString("occurredAt");
    }

    private void failed() {
        loading = false;
        status.setText(R.string.group_ui_contacts_failed);
        more.setText(R.string.group_requests_retry);
        more.setVisibility(View.VISIBLE);
    }

    private void respond(JSONObject item, PendingRequest.Action action) {
        if (updating || !rows.contains(item) || !"PENDING".equals(item.optString("status"))) return;
        boolean sent = item.optLong("senderId") == accountId();
        if (sent != (action == PendingRequest.Action.CANCEL)) return;
        updating = true;
        status.setVisibility(View.VISIBLE);
        status.setText(R.string.group_contact_processing);
        adapter.notifyItemChanged(rows.indexOf(item));
        long me = accountId();
        run(() -> {
            PendingRequest row = new PendingRequest(me, sent, item.getLong("requestId"), item.getLong("senderId"),
                    item.getLong("receiverId"), item.getString("status"), item.getString("createdAt"));
            String path = row.path(action);
            if (action == PendingRequest.Action.CANCEL) {
                deleteNoContent(path);
                return R.string.group_request_cancelled;
            }
            JSONObject response = post(path, new JSONObject());
            if (!row.matchesResponse(action, me, response.getLong("requestId"), response.getLong("senderId"),
                    response.getLong("receiverId"), response.getString("status"))) return R.string.group_contact_uncertain;
            return action == PendingRequest.Action.ACCEPT
                    ? R.string.group_ui_request_accepted : R.string.group_ui_request_declined;
        }, this::done, () -> done(R.string.group_contact_uncertain));
    }

    private void done(int label) {
        updating = false;
        Toast.makeText(this, label, Toast.LENGTH_SHORT).show();
        refresh();
    }

    @Override protected void onDestroy() {
        if (prompt != null) prompt.dismiss();
        super.onDestroy();
    }

    private final class Requests extends RecyclerView.Adapter<Holder> {
        @NonNull @Override public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new Holder(LayoutInflater.from(parent.getContext()).inflate(R.layout.group_item_request, parent, false));
        }

        @Override public void onBindViewHolder(@NonNull Holder holder, int position) {
            JSONObject item = rows.get(position);
            JSONObject person = item.optJSONObject("otherUser");
            String name = person.optString("displayName");
            boolean sent = item.optLong("senderId") == accountId();
            boolean pending = "PENDING".equals(item.optString("status"));
            int label = pending ? R.string.group_request_incoming : "REJECTED".equals(item.optString("status"))
                    ? R.string.social_declined : sent ? R.string.social_they_accepted : R.string.social_you_accepted;
            holder.name.setText(tab == 0 ? getString(label, name) : name);
            bindPersonAvatar(holder.itemView.findViewById(R.id.groupPersonAvatar), name,
                    person.optLong("avatarFileId"), person.optLong("userId"));
            try {
                holder.detail.setText(time.format(Instant.parse(item.optString("occurredAt"))));
            } catch (java.time.DateTimeException invalid) { holder.detail.setText(""); }
            holder.itemView.findViewById(R.id.requestActions).setVisibility(pending ? View.VISIBLE : View.GONE);
            holder.accept.setVisibility(sent ? View.GONE : View.VISIBLE);
            holder.decline.setText(sent ? R.string.group_request_cancel : R.string.group_request_reject);
            holder.accept.setEnabled(!updating);
            holder.decline.setEnabled(!updating);
            holder.accept.setOnClickListener(v -> respond(item, PendingRequest.Action.ACCEPT));
            holder.decline.setOnClickListener(v -> {
                if (!sent) respond(item, PendingRequest.Action.REJECT);
                else prompt = new MaterialAlertDialogBuilder(GroupFriendRequestsActivity.this)
                        .setMessage(getString(R.string.group_request_outgoing, name))
                        .setNegativeButton(android.R.string.cancel, null)
                        .setPositiveButton(R.string.group_request_cancel,
                                (d, which) -> respond(item, PendingRequest.Action.CANCEL)).show();
            });
        }
        @Override public int getItemCount() { return rows.size(); }
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        final TextView name, detail, accept, decline;
        Holder(View view) {
            super(view);
            name = view.findViewById(R.id.groupPersonName);
            detail = view.findViewById(R.id.groupPersonHandle);
            accept = view.findViewById(R.id.requestAccept);
            decline = view.findViewById(R.id.requestDecline);
        }
    }
}
