package com.example.chatapp.chat;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;
import com.example.chatapp.R;
import java.io.IOException;
import org.json.JSONObject;

/** Read-only public fields. A direct conversation ID is never a user ID. */
public final class PublicProfileActivity extends ChatActivity {
    private static final String USER = "profile.user";
    private static final String CONVERSATION = "profile.conversation";
    private TextView status;
    private View retry;
    private boolean loading;

    static Intent forUser(Context context, long userId) {
        return new Intent(context, PublicProfileActivity.class).putExtra(USER, userId);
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
        refresh();
    }

    @Override void onChatConnected() { /* Profile loading is independent of the socket. */ }
    @Override protected void onConversationChanged(long conversationId) {}

    @Override protected void refresh() {
        if (loading) return;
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
        String name = profile.optString("displayName");
        String bio = profile.isNull("bio") ? "" : profile.optString("bio").strip();
        bindAvatar(findViewById(R.id.publicProfileAvatar), name, ChatData.id(profile, "avatarFileId"));
        ((TextView) findViewById(R.id.publicProfileName)).setText(name);
        ((TextView) findViewById(R.id.publicProfileBio)).setText(bio);
        findViewById(R.id.publicProfileAbout).setVisibility(bio.isEmpty() ? View.GONE : View.VISIBLE);
        status.setVisibility(View.GONE);
        findViewById(R.id.publicProfileContent).setVisibility(View.VISIBLE);
    }
}
