package com.example.chatapp.group;

import android.content.Intent;
import android.net.Uri;
import android.widget.TextView;
import androidx.lifecycle.Lifecycle;
import com.example.chatapp.R;
import com.example.chatapp.chat.ChatActivity;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

abstract class GroupActivity extends ChatActivity {
    static final String CHAT_ID = "chat_id";

    @Override protected final boolean usesDirectEvents() { return false; }
    @Override protected final void onConversationChanged(long id) { refresh(); }

    abstract GroupEventRouter.Screen eventScreen();

    @Override protected final boolean usesChatEvents() { return true; }

    @Override protected void onStart() {
        super.onStart();
        if (!isFinishing()) refresh();
    }

    private boolean refreshQueued;

    @Override protected final void onChatEvent(String type, JSONObject data) {
        GroupEventRouter.Action action = GroupEventRouter.route(eventScreen(), accountId(), groupId(), type, data);
        if (action == GroupEventRouter.Action.CLOSE) {
            finish();
        } else if (action != GroupEventRouter.Action.IGNORE && !refreshQueued) {
            // Wait for earlier reads to deliver their snapshots before refreshing again.
            refreshQueued = true;
            run(() -> true, ignored -> {
                refreshQueued = false;
                if (getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.STARTED)) refresh();
            }, () -> refreshQueued = false);
        }
    }

    final void screen(int layout, int title) {
        setContentView(layout);
        bindScreenInsets();
        setTitle(title);
        ((TextView) findViewById(R.id.toolbarTitle)).setText(title);
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
    }

    final void bindPerson(android.widget.ImageView view, String name, long avatarId, long userId) {
        bindPersonAvatar(view, name, avatarId, userId);
    }

    final long groupId() { return groupId(getIntent()); }

    // Both screens must verify the current member before enabling manager actions.
    static String viewerRole(JSONObject detail, long me) {
        JSONArray members = detail.optJSONArray("members");
        if (me <= 0 || members == null) return "";
        JSONObject summary = detail.optJSONObject("group");
        if (summary != null && !summary.isNull("id")
                && !summary.optString("id").equals(detail.optString("conversationId"))) return "";
        String summaryRole = summary == null || summary.isNull("role") ? "" : summary.optString("role");
        for (int i = 0; i < members.length(); i++) {
            JSONObject member = members.optJSONObject(i);
            if (member == null || !Long.toString(me).equals(member.optString("userId"))) continue;
            String role = member.isNull("role") ? "" : member.optString("role");
            if (role.isEmpty()) return summaryRole;
            return summaryRole.isEmpty() || role.equals(summaryRole) ? role : "";
        }
        return "";
    }

    static int memberError(Exception failure) {
        switch (httpStatus(failure)) {
            case 403: return R.string.group_members_forbidden;
            case 404: return R.string.group_members_missing;
            case 409:
                if ("GROUP_FULL".equals(apiErrorCode(failure))) return R.string.group_ui_member_limit_reached;
                if ("GROUP_CLOSED".equals(apiErrorCode(failure))) return R.string.group_members_closed;
                return R.string.group_members_changed;
            default: return R.string.group_contact_uncertain;
        }
    }

    static int contactError(Exception failure) {
        switch (httpStatus(failure)) {
            case 403: return R.string.group_ui_permission_denied;
            case 404: return R.string.group_contact_missing;
            case 409: return R.string.group_contact_conflict;
            default: return R.string.group_contact_uncertain;
        }
    }

    static long groupId(Intent intent) {
        String id = intent.getStringExtra(CHAT_ID);
        try {
            return id == null ? intent.getLongExtra(CHAT_ID, 0) : Long.parseLong(id);
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    // All pages must use the same query. A page of direct chats can precede the first group.
    final List<JSONObject> pages(String path) throws Exception {
        String query = path + (path.contains("?") ? "&" : "?") + "limit=50";
        List<JSONObject> rows = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        String cursor = null;
        do {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            JSONObject page = get(query + (cursor == null ? "" : "&cursor=" + Uri.encode(cursor)));
            JSONArray items = page.getJSONArray("items");
            for (int i = 0; i < items.length(); i++) rows.add(items.getJSONObject(i));
            cursor = page.isNull("nextCursor") ? null : page.getString("nextCursor");
            if (cursor != null && (cursor.isBlank() || !seen.add(cursor))) {
                throw new IOException("Invalid page cursor");
            }
        } while (cursor != null);
        return rows;
    }
}
