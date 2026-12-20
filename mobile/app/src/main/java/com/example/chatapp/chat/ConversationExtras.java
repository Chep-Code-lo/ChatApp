package com.example.chatapp.chat;

import android.net.Uri;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;
import com.example.chatapp.R;
import java.util.List;
import org.json.JSONObject;

/** Supplemental data must never advance the message cursor or fail a successful history load. */
final class ConversationExtras {
    private final ChatConversationActivity host;
    private final long conversation;
    private final View banner;
    private long peer, request;
    private boolean responding, reading, reload;
    private String next;

    ConversationExtras(ChatConversationActivity host, long conversation) {
        this.host = host;
        this.conversation = conversation;
        banner = host.findViewById(R.id.chatFriendRequest);
    }

    void bind(long user) {
        if (banner == null || user <= 0 || peer == user) return;
        peer = user;
        checkRequest();
    }

    void checkRequest() {
        if (banner == null || peer == 0 || responding) return;
        host.run(() -> host.get("/friend-activity?view=received&peer=" + peer + "&limit=1")
                .getJSONArray("items").optJSONObject(0), item -> {
            request = 0;
            banner.setVisibility(View.GONE);
            if (item == null || item.optLong("senderId") != peer || item.optLong("receiverId") != host.accountId()
                    || !"PENDING".equals(item.optString("status")) || item.optLong("requestId") <= 0) return;
            JSONObject person = item.optJSONObject("otherUser");
            if (person == null || person.optLong("userId") != peer) return;
            request = item.optLong("requestId");
            String name = person.optString("displayName");
            host.bindPersonAvatar(banner.findViewById(R.id.groupPersonAvatar), name,
                    person.optLong("avatarFileId"), peer);
            banner.<TextView>findViewById(R.id.groupPersonName).setText(host.getString(R.string.group_request_incoming,name));
            banner.findViewById(R.id.groupPersonHandle).setVisibility(View.GONE);
            banner.findViewById(R.id.requestAccept).setOnClickListener(v -> respond(true));
            banner.findViewById(R.id.requestDecline).setOnClickListener(v -> respond(false));
            banner.setVisibility(View.VISIBLE);
        }, () -> banner.setVisibility(View.GONE));
    }

    private void respond(boolean accept) {
        if (responding || request <= 0 || !host.foreground) return;
        long id = request;
        responding = true;
        banner.findViewById(R.id.requestAccept).setEnabled(false);
        banner.findViewById(R.id.requestDecline).setEnabled(false);
        host.run(() -> host.post("/friend-requests/" + id + (accept ? "/accept" : "/reject"),new JSONObject()),
                result -> {
                    boolean valid = result != null && result.optLong("requestId") == id
                            && result.optLong("senderId") == peer && result.optLong("receiverId") == host.accountId()
                            && (accept ? "ACCEPTED" : "REJECTED").equals(result.optString("status"));
                    done(!valid ? R.string.group_contact_uncertain : accept
                            ? R.string.group_ui_request_accepted : R.string.group_ui_request_declined);
                }, () -> done(R.string.group_contact_uncertain));
    }

    private void done(int label) {
        responding = false;
        request = 0;
        banner.setVisibility(View.GONE);
        banner.findViewById(R.id.requestAccept).setEnabled(true);
        banner.findViewById(R.id.requestDecline).setEnabled(true);
        Toast.makeText(host,label,Toast.LENGTH_SHORT).show();
        checkRequest();
    }

    void calls(boolean older) {
        if (reading) { if (!older) reload = true; return; }
        if (older && next == null) return;
        String cursor = older ? next : null;
        reading = true;
        host.run(() -> host.get("/conversations/" + conversation + "/call-history?limit=30"
                + (cursor == null ? "" : "&cursor=" + Uri.encode(cursor))), page -> {
            if (page != null && page.optJSONArray("items") != null) {
                String following = ChatData.cursor(page);
                if (older || next == null) next = following != null && !following.equals(cursor) ? following : null;
                host.mergeCalls(ChatActivity.items(page));
            }
            finished();
        }, this::finished);
    }

    private void finished() {
        reading = false;
        if (reload) {
            reload = false;
            calls(false);
        }
    }
}
