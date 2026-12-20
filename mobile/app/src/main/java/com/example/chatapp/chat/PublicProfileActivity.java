package com.example.chatapp.chat;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.example.chatapp.R;
import java.io.IOException;
import org.json.JSONObject;

/** Resolve a conversation to its peer before allowing any account action. */
public final class PublicProfileActivity extends ChatActivity {
    private static final String USER = "profile.user";
    private static final String CONVERSATION = "profile.conversation";
    private TextView status;
    private View retry;
    private boolean loading;
    private boolean changing;
    private boolean reloadProfile;
    private int profileVersion;
    private long peer;
    private String displayName;
    private ChatForward cards;
    private androidx.appcompat.app.AlertDialog confirm;

    static Intent forUser(Context context, long userId) {
        return new Intent(context, PublicProfileActivity.class).putExtra(USER, userId);
    }

    static Intent fromChat(Context context, long userId) {
        return forUser(context, userId).putExtra("profile.returnToChat", true);
    }

    static Intent forConversation(Context context, long conversationId) {
        return new Intent(context, PublicProfileActivity.class).putExtra(CONVERSATION, conversationId);
    }

    @Override protected void showInitialScreen(Bundle state) {
        setContentView(R.layout.chat_activity_public_profile);
        bindScreenInsets();
        setTitle(R.string.common_profile);
        ((TextView) findViewById(R.id.toolbarTitle)).setText(R.string.common_profile);
        findViewById(R.id.backButton).setOnClickListener(v -> finish());
        status = findViewById(R.id.publicProfileStatus);
        retry = findViewById(R.id.publicProfileRetry);
        retry.setOnClickListener(v -> refresh());
        cards = new ChatForward(this, () -> {});
        findViewById(R.id.profileShare).setOnClickListener(v -> {
            if (ready()) cards.shareContact(peer, displayName);
        });
        findViewById(R.id.profileMessage).setOnClickListener(v -> message());
        findViewById(R.id.profileCall).setOnClickListener(v -> {
            if (ready()) calls.start(peer);
        });
        refresh();
    }

    @Override void onChatConnected() {
        if (peer > 0) refresh();
    }
    @Override protected void onConversationChanged(long conversationId) {}

    @Override protected void refresh() {
        if (loading || changing) return;
        if (confirm != null) confirm.dismiss();
        profileVersion++;
        reloadProfile = false;
        status.setVisibility(View.VISIBLE);
        findViewById(R.id.publicProfileContent).setVisibility(View.GONE);
        loading = true;
        status.setText(R.string.auth_profile_loading);
        retry.setVisibility(View.GONE);
        long user = getIntent().getLongExtra(USER, 0);
        long conversation = getIntent().getLongExtra(CONVERSATION, 0);
        run(() -> {
            long target = user;
            if (conversation > 0) {
                target = new ChatHistoryPage.Detail(session.data.getConversation(conversation),
                        conversation, accountId(), false).peerId;
            }
            if (target <= 0 || target == accountId()) throw new IOException("Invalid profile target");
            JSONObject profile = get("/users/" + target);
            if (ChatData.id(profile, "userId") != target || !(profile.opt("displayName") instanceof String)
                    || profile.getString("displayName").isBlank()) {
                throw new IOException("Unexpected public profile");
            }
            return profile;
        }, this::showProfile, () -> {
            loading = false;
            status.setText(R.string.auth_profile_load_failed);
            retry.setVisibility(View.VISIBLE);
        });
    }

    private void showProfile(JSONObject profile) {
        loading = false;
        if (reloadProfile) {
            refresh();
            return;
        }
        String name = profile.optString("displayName");
        peer = ChatData.id(profile, "userId");
        displayName = name;
        bindCover(ChatData.id(profile, "coverFileId"));
        boolean friend = profile.optBoolean("friend");
        boolean blocked = profile.optBoolean("blockedByMe");
        boolean allowed = !blocked && profile.optBoolean("canContact", true);
        findViewById(R.id.profileCommunication).setVisibility(allowed ? View.VISIBLE : View.GONE);
        findViewById(R.id.profileCall).setVisibility(friend ? View.VISIBLE : View.GONE);
        MaterialButton add = findViewById(R.id.profileAddFriend);
        add.setVisibility(allowed && !friend ? View.VISIBLE : View.GONE);
        if (allowed && !friend) loadInvitation(add, peer);
        TextView block = findViewById(R.id.profileBlock);
        block.setText(blocked ? R.string.profile_unblock : R.string.profile_block);
        block.setOnClickListener(v -> confirmChange(false, !blocked));
        View remove = findViewById(R.id.profileUnfriend);
        remove.setVisibility(friend ? View.VISIBLE : View.GONE);
        remove.setOnClickListener(v -> confirmChange(true, false));
        String bio = profile.isNull("bio") ? "" : profile.optString("bio").strip();
        bindAvatar(findViewById(R.id.publicProfileAvatar), name, ChatData.id(profile, "avatarFileId"));
        ((TextView) findViewById(R.id.publicProfileName)).setText(name);
        ((TextView) findViewById(R.id.publicProfileBio)).setText(bio);
        findViewById(R.id.publicProfileAbout).setVisibility(bio.isEmpty() ? View.GONE : View.VISIBLE);
        status.setVisibility(View.GONE);
        findViewById(R.id.publicProfileContent).setVisibility(View.VISIBLE);
    }

    private void loadInvitation(MaterialButton button, long target) {
        int version = profileVersion;
        button.setEnabled(false);
        button.setOnClickListener(null);
        button.setIconResource(R.drawable.chat_ic_friend_request);
        button.setText(R.string.group_contact_processing);
        runWhile(() -> version == profileVersion, () -> {
            JSONObject incoming = pending(target, true);
            return incoming != null ? incoming : pending(target, false);
        }, request -> {
            long id = ChatData.id(request, "requestId");
            boolean sent = ChatData.id(request, "senderId") == accountId();
            button.setText(id == 0 ? R.string.profile_add_friend
                    : sent ? R.string.group_requests_sent : R.string.group_request_accept);
            if (id != 0) button.setIconResource(R.drawable.lucide_check);
            button.setEnabled(true);
            button.setOnClickListener(v -> {
                if (!ready() || version != profileVersion) return;
                if (!sent) {
                    updateInvitation(button, target, id, false);
                    return;
                }
                confirm = new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.group_request_cancel)
                        .setMessage(getString(R.string.group_request_outgoing, displayName))
                        .setNegativeButton(R.string.common_cancel, null)
                        .setPositiveButton(R.string.group_request_cancel, (d, which) -> {
                            if (ready() && version == profileVersion) updateInvitation(button, target, id, true);
                        }).show();
            });
        }, () -> {
            button.setText(R.string.group_requests_retry);
            button.setEnabled(true);
            button.setOnClickListener(v -> { if (ready()) refresh(); });
        });
    }

    private JSONObject pending(long target, boolean incoming) throws Exception {
        String view = incoming ? "received" : "sent";
        var items = get("/friend-activity?view=" + view + "&peer=" + target + "&limit=1")
                .getJSONArray("items");
        if (items.length() == 0) return null;
        JSONObject item = items.getJSONObject(0);
        checkInvitation(item, target, incoming, "PENDING");
        return item;
    }

    private void checkInvitation(JSONObject item, long target, boolean incoming, String status) throws IOException {
        if (ChatData.id(item, "requestId") == 0 || !status.equals(item.optString("status"))
                || ChatData.id(item, "senderId") != (incoming ? target : accountId())
                || ChatData.id(item, "receiverId") != (incoming ? accountId() : target)) {
            throw new IOException("Unexpected friend request");
        }
    }

    private void updateInvitation(MaterialButton button, long target, long id, boolean cancel) {
        changing = true;
        button.setEnabled(false);
        button.setText(R.string.group_contact_processing);
        runWithError(() -> {
            if (id == 0) {
                JSONObject created = post("/friend-requests", new JSONObject().put("receiverId", target));
                checkInvitation(created, target, false, "PENDING");
                return R.string.group_ui_request_success;
            }
            String path = "/friend-requests/" + id;
            if (cancel) {
                deleteNoContent(path);
                return R.string.group_request_cancelled;
            }
            JSONObject accepted = post(path + "/accept", new JSONObject());
            checkInvitation(accepted, target, true, "ACCEPTED");
            if (ChatData.id(accepted, "requestId") != id) throw new IOException("Unexpected request id");
            return R.string.group_ui_request_accepted;
        }, this::changed, error -> changed(httpStatus(error) == 409
                ? R.string.group_contact_conflict : R.string.group_contact_uncertain));
    }

    private boolean ready() {
        return foreground && sessionIdentity() != null && peer > 0 && !loading && !changing;
    }

    private void message() {
        if (!ready()) return;
        if (getIntent().getBooleanExtra("profile.returnToChat", false)) {
            finish();
            return;
        }
        changing = true;
        long target = peer;
        long current = getIntent().getLongExtra(CONVERSATION, 0);
        run(() -> current > 0 ? current : ChatData.directConversationId(
                session.data.openDirectConversation(target), accountId(), target), id -> {
            changing = false;
            if (ready()) startActivity(ChatConversationActivity.intent(this, id, 0));
        }, () -> {
            changing = false;
            loadError();
        });
    }

    private void confirmChange(boolean unfriend, boolean block) {
        if (!ready() || (confirm != null && confirm.isShowing())) return;
        int action = unfriend ? R.string.group_contact_remove
                : block ? R.string.profile_block : R.string.profile_unblock;
        String detail = unfriend ? getString(R.string.group_contact_remove_confirm, displayName)
                : block ? getString(R.string.profile_block_detail, displayName) : displayName;
        confirm = new MaterialAlertDialogBuilder(this)
                .setTitle(action).setMessage(detail)
                .setNegativeButton(R.string.common_cancel, null)
                .setPositiveButton(action, (dialog, which) -> change(unfriend, block)).show();
    }

    private void change(boolean unfriend, boolean block) {
        if (!ready()) return;
        changing = true;
        long target = peer;
        findViewById(R.id.publicProfileContent).setVisibility(View.GONE);
        status.setVisibility(View.VISIBLE);
        status.setText(R.string.group_contact_processing);
        run(() -> {
            String path = "/users/me/blocks/" + target;
            if (unfriend) deleteNoContent("/friends/" + target);
            else if (block) {
                if (putShared(path, new JSONObject()) != null) throw new IOException("Expected HTTP 204");
            } else deleteNoContent(path);
            return unfriend ? R.string.group_contact_removed
                    : block ? R.string.profile_blocked : R.string.profile_unblocked;
        }, this::changed, () -> changed(R.string.group_contact_uncertain));
    }

    private void changed(int notice) {
        changing = false;
        Toast.makeText(this, notice, Toast.LENGTH_SHORT).show();
        refresh();
    }

    @Override protected void onChatEvent(String type, JSONObject data) {
        if (data == null) return;
        long other;
        if ("friend.request.created".equals(type)) other = ChatData.id(data.optJSONObject("sender"), "userId");
        else if ("friend.request.updated".equals(type)) other = ChatData.id(data.optJSONObject("otherUser"), "userId");
        else if ("friend.removed".equals(type)) other = ChatData.id(data, "userId");
        else return;
        if (peer > 0 && peer != other) return;
        if (loading) reloadProfile = true;
        else refresh();
    }

    @Override protected void onDestroy() {
        if (confirm != null) confirm.dismiss();
        if (cards != null) cards.close();
        super.onDestroy();
    }
}
