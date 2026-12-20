package com.example.chatapp.chat;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.example.chatapp.group.GroupAddFriendActivity;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Resolve a direct conversation for video only after the user chooses that action. */
public final class CallsActivity extends ChatActivity {
    private final Map<Long, ConversationRow> people = new LinkedHashMap<>();
    private ConversationAdapter adapter;
    private TextView status;
    private boolean loading, refreshPending;

    @Override protected void showInitialScreen(Bundle state) {
        setContentView(R.layout.chat_activity_calls);
        bindScreenInsets();
        ((TextView) findViewById(R.id.toolbarTitle)).setText(R.string.media_call_title);
        findViewById(R.id.backButton).setOnClickListener(v -> finish());
        ImageView add = findViewById(R.id.actionButton);
        add.setVisibility(View.VISIBLE);
        add.setImageResource(R.drawable.lucide_plus);
        add.setContentDescription(getString(R.string.quick_friend));
        add.setOnClickListener(v -> startActivity(new Intent(this, GroupAddFriendActivity.class)));
        findViewById(R.id.callAddFriend).setOnClickListener(v -> add.performClick());
        status = findViewById(R.id.callState);
        adapter = new ConversationAdapter(this, this::confirmCall, null);
        RecyclerView list = findViewById(R.id.callPeople);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setAdapter(adapter);
    }

    @Override protected void onStart() {
        super.onStart();
        if (foreground) refresh();
    }

    @Override protected void refresh() {
        if (loading) refreshPending = true;
        else load(null);
    }

    @Override protected void onChatEvent(String type, org.json.JSONObject data) {
        if (friendsChanged(type, data)) refresh();
    }

    private boolean restartIfChanged() {
        loading = false;
        if (!refreshPending) return false;
        refreshPending = false;
        if (foreground) load(null);
        return true;
    }
    @Override protected void onConversationChanged(long id) {}

    private void load(String cursor) {
        if (loading) return;
        loading = true;
        findViewById(R.id.callEmpty).setVisibility(View.GONE);
        status.setVisibility(View.VISIBLE);
        status.setOnClickListener(null);
        status.setText(R.string.chat_loading);
        String path = "/friends" + PAGE + (cursor == null ? "" : "&cursor=" + Uri.encode(cursor));
        run(() -> new ChatDirectoryPage(ChatDirectoryQuery.Source.USERS, get(path), this::messagePreview), page -> {
            if (restartIfChanged()) return;
            if (cursor == null) people.clear();
            for (ConversationRow person : page.rows) {
                if (person.id != accountId()) people.put(person.id, person);
            }
            adapter.submitList(List.copyOf(people.values()));
            if (page.next != null && !page.next.equals(cursor)) {
                status.setText(R.string.directory_more);
                status.setOnClickListener(v -> load(page.next));
            } else if (people.isEmpty()) {
                status.setVisibility(View.GONE);
                findViewById(R.id.callEmpty).setVisibility(View.VISIBLE);
            } else status.setVisibility(View.GONE);
        }, () -> {
            if (restartIfChanged()) return;
            status.setText(R.string.group_ui_contacts_failed);
            status.setOnClickListener(v -> load(cursor));
        });
    }

    private void confirmCall(ConversationRow person) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.call_confirm, person.title))
                .setNegativeButton(R.string.common_cancel, null)
                .setNeutralButton(R.string.media_video_call, (dialog, which) -> {
                    if (!foreground || sessionIdentity() == null || calls.isActive()) return;
                    long me = accountId();
                    runWhile(() -> foreground && !calls.isActive(),
                            () -> ChatData.directConversationId(session.data.openDirectConversation(person.id), me, person.id),
                            id -> rooms.start(id,true), this::loadError);
                })
                .setPositiveButton(R.string.media_voice_call, (dialog, which) -> {
                    if (foreground && sessionIdentity() != null) calls.start(person.id);
                }).show();
    }
}
