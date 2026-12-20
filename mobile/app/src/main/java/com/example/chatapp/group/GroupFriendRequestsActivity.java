package com.example.chatapp.group;

import android.net.Uri;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.Lifecycle;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.google.android.material.tabs.TabLayout;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public final class GroupFriendRequestsActivity extends GroupActivity {
    @Override GroupEventRouter.Screen eventScreen() {
        return GroupEventRouter.Screen.REQUESTS;
    }

    private static final String SENT = "requests.sent";
    private final List<PendingRequest> rows = new ArrayList<>();
    private final Set<Long> ids = new HashSet<>(), fetchingNames = new HashSet<>();
    private final Map<Long, String> names = new HashMap<>();
    private final Set<String> cursors = new HashSet<>();
    private final Requests adapter = new Requests();
    private final DateTimeFormatter time = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
            .withZone(ZoneId.systemDefault());
    private TextView status, more;
    private RecyclerView list;
    private boolean sent, loading, updating;
    private AlertDialog prompt;
    private int version;
    private String cursor;

    @Override protected void showInitialScreen(Bundle state) {
        screen(R.layout.group_activity_requests, R.string.group_requests_title);
        status = findViewById(R.id.groupRequestsStatus);
        more = findViewById(R.id.groupRequestsMore);
        list = findViewById(R.id.groupRequestsList);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(adapter);
        more.setOnClickListener(v -> load());
        TabLayout tabs = findViewById(R.id.groupRequestsTabs);
        sent = state != null && state.getBoolean(SENT);
        tabs.selectTab(tabs.getTabAt(sent ? 1 : 0));
        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override public void onTabSelected(TabLayout.Tab tab) {
                sent = tab.getPosition() == 1;
                refresh();
            }
            @Override public void onTabReselected(TabLayout.Tab tab) { if (!loading) refresh(); }
            @Override public void onTabUnselected(TabLayout.Tab tab) { }
        });
    }

    @Override protected void onSaveInstanceState(@NonNull Bundle state) {
        state.putBoolean(SENT, sent);
        super.onSaveInstanceState(state);
    }

    @Override protected void refresh() {
        if (prompt != null) prompt.dismiss();
        version++;
        loading = false;
        cursor = null;
        cursors.clear();
        ids.clear();
        rows.clear();
        names.clear();
        fetchingNames.clear();
        adapter.notifyDataSetChanged();
        load();
    }

    private void load() {
        if (loading) return;
        loading = true;
        int ticket = version;
        boolean outgoing = sent;
        long me = accountId();
        String path = "/friend-requests?direction=" + (outgoing ? "sent" : "received")
                + (cursor == null ? "" : "&cursor=" + Uri.encode(cursor));
        more.setVisibility(View.GONE);
        status.setText(R.string.group_ui_loading);
        run(() -> {
            JSONObject page = get(path);
            JSONArray items = page.getJSONArray("items");
            List<PendingRequest> requests = new ArrayList<>();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                requests.add(new PendingRequest(me, outgoing, item.getLong("requestId"),
                        item.getLong("senderId"), item.getLong("receiverId"),
                        item.getString("status"), item.getString("createdAt")));
            }
            String next = page.isNull("nextCursor") ? null : page.getString("nextCursor");
            return new Page(requests, next);
        }, page -> {
            if (ticket != version) return;
            if (page.next != null && (page.next.isBlank() || !cursors.add(page.next))) {
                failed();
                return;
            }
            loading = false;
            cursor = page.next;
            int start = rows.size();
            for (PendingRequest row : page.items) if (ids.add(row.requestId)) rows.add(row);
            if (rows.size() > start) adapter.notifyItemRangeInserted(start, rows.size() - start);
            status.setText(!rows.isEmpty() ? R.string.group_requests_hint
                    : sent ? R.string.group_requests_no_sent : R.string.group_requests_no_received);
            more.setText(R.string.group_requests_more);
            more.setVisibility(cursor == null ? View.GONE : View.VISIBLE);
        }, () -> { if (ticket == version) failed(); });
    }

    private void failed() {
        loading = false;
        status.setText(R.string.group_ui_contacts_failed);
        more.setText(R.string.group_requests_retry);
        more.setVisibility(View.VISIBLE);
    }

    private void resolveName(PendingRequest row) {
        if (updating || !fetchingNames.isEmpty()) return;
        long peer = row.peerId;
        if (names.containsKey(peer)) {
            showActions(row, names.get(peer));
            return;
        }
        fetchingNames.add(peer);
        int ticket = version;
        adapter.notifyItemChanged(rows.indexOf(row));
        run(() -> {
            JSONObject profile = get("/users/" + peer);
            String name = profile.isNull("displayName") ? "" : profile.getString("displayName").strip();
            if (profile.getLong("userId") != peer || name.isEmpty()) {
                throw new IllegalArgumentException("Invalid profile");
            }
            return name;
        }, name -> {
            if (ticket != version) return;
            fetchingNames.remove(peer);
            names.put(peer, name);
            adapter.notifyItemChanged(rows.indexOf(row));
            showActions(row, name);
        }, () -> {
            if (ticket != version) return;
            fetchingNames.remove(peer);
            adapter.notifyItemChanged(rows.indexOf(row));
            Toast.makeText(this, R.string.group_requests_profile_error, Toast.LENGTH_SHORT).show();
            showActions(row, getString(R.string.group_requests_user, peer));
        });
    }

    private void showActions(PendingRequest row, String name) {
        if (updating || !getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)
                || !rows.contains(row) || (prompt != null && prompt.isShowing())) return;
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.group_requests_title)
                .setNegativeButton(android.R.string.cancel, null);
        if (row.sent) {
            dialog.setMessage(getString(R.string.group_request_outgoing, name))
                    .setPositiveButton(R.string.group_request_cancel,
                            (d, i) -> respond(row, PendingRequest.Action.CANCEL));
        } else {
            dialog.setMessage(getString(R.string.group_request_incoming, name))
                    .setPositiveButton(R.string.group_request_accept,
                            (d, i) -> respond(row, PendingRequest.Action.ACCEPT))
                    .setNeutralButton(R.string.group_request_reject,
                            (d, i) -> respond(row, PendingRequest.Action.REJECT));
        }
        prompt = dialog.show();
    }

    private void respond(PendingRequest row, PendingRequest.Action action) {
        if (updating || sent != row.sent || !rows.contains(row)) return;
        updating = true;
        status.setText(R.string.group_contact_processing);
        long me = accountId();
        run(() -> {
            try {
                String path = row.path(action);
                if (action == PendingRequest.Action.CANCEL) {
                    deleteNoContent(path);
                    return R.string.group_request_cancelled;
                }
                JSONObject reply = post(path, new JSONObject());
                if (!row.matchesResponse(action, me, reply.getLong("requestId"), reply.getLong("senderId"),
                        reply.getLong("receiverId"), reply.getString("status"))) {
                    return R.string.group_contact_uncertain;
                }
                return action == PendingRequest.Action.ACCEPT
                        ? R.string.group_ui_request_accepted : R.string.group_ui_request_declined;
            } catch (Exception error) {
                return contactError(error);
            }
        }, this::finishResponse, () -> finishResponse(R.string.group_contact_uncertain));
    }

    private void finishResponse(int message) {
        updating = false;
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        refresh();
    }

    @Override protected void onDestroy() {
        if (prompt != null) prompt.dismiss();
        super.onDestroy();
    }

    private static final class Page {
        final List<PendingRequest> items;
        final String next;
        Page(List<PendingRequest> items, String next) { this.items = items; this.next = next; }
    }

    private final class Requests extends RecyclerView.Adapter<Holder> {
        @NonNull @Override public Holder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new Holder(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.group_item_person, parent, false));
        }

        @Override public void onBindViewHolder(@NonNull Holder holder, int position) {
            PendingRequest row = rows.get(position);
            holder.name.setText(names.getOrDefault(row.peerId, getString(R.string.group_requests_user, row.peerId)));
            bindAvatar(holder.itemView.findViewById(R.id.groupPersonAvatar), holder.name.getText().toString(), 0);
            holder.detail.setText(fetchingNames.contains(row.peerId)
                    ? getString(R.string.group_ui_loading) : time.format(row.createdAt));
            holder.itemView.setOnClickListener(v -> {
                int index = holder.getBindingAdapterPosition();
                if (index != RecyclerView.NO_POSITION && rows.get(index) == row) resolveName(row);
            });
        }

        @Override public int getItemCount() { return rows.size(); }
    }

    private static final class Holder extends RecyclerView.ViewHolder {
        final TextView name, detail;
        Holder(View view) {
            super(view);
            name = view.findViewById(R.id.groupPersonName);
            detail = view.findViewById(R.id.groupPersonHandle);
            view.findViewById(R.id.groupPersonCheck).setVisibility(View.GONE);
            ((ImageView) view.findViewById(R.id.groupPersonAvatar)).setImageResource(R.drawable.lucide_user);
        }
    }
}
