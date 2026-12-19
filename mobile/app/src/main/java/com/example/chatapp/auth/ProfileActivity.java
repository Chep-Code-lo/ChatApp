package com.example.chatapp.auth;

import android.os.Bundle;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.TextView;
import com.example.chatapp.R;
import com.example.chatapp.chat.ChatActivity;
import java.io.IOException;
import org.json.JSONObject;

public final class ProfileActivity extends ChatActivity {
    private TextView name, initials, contact, bio;
    private View retry;
    private boolean loading;

    @Override
    protected boolean usesDirectEvents() {
        return false;
    }

    @Override
    protected void showInitialScreen(Bundle state) {
        setContentView(R.layout.auth_activity_profile);
        this.<TextView>findViewById(R.id.toolbarTitle).setText(R.string.auth_profile_title);
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
        name = findViewById(R.id.authProfileName);
        initials = findViewById(R.id.authAvatarInitials);
        contact = findViewById(R.id.authProfileEmail);
        bio = findViewById(R.id.authProfileBio);
        retry = findViewById(R.id.authProfileRetry);
        retry.setOnClickListener(view -> refresh());

        findViewById(R.id.authEditProfileButton).setEnabled(false);
        findViewById(R.id.authLogoutButton).setEnabled(false);
        CompoundButton theme = findViewById(R.id.authDarkMode);
        theme.setChecked(getResources().getConfiguration().isNightModeActive());
        theme.setEnabled(false);
    }

    @Override
    protected void refresh() {
        if (loading) return;
        loading = true;
        retry.setVisibility(View.GONE);
        name.setText(R.string.auth_profile_loading);
        initials.setText(null);
        showOptional(contact, "");
        showOptional(bio, "");
        run(() -> {
            JSONObject profile = get("/users/me");
            if (profile == null || !Long.toString(accountId()).equals(profile.opt("userId"))
                    || field(profile, "displayName").isEmpty()) {
                throw new IOException("Invalid profile for current session");
            }
            return profile;
        }, this::bindProfile, () -> {
            loading = false;
            name.setText(R.string.auth_profile_load_failed);
            retry.setVisibility(View.VISIBLE);
        });
    }

    private void bindProfile(JSONObject profile) {
        loading = false;
        String displayName = field(profile, "displayName");
        name.setText(displayName);
        StringBuilder letters = new StringBuilder();
        letters.appendCodePoint(Character.toUpperCase(displayName.codePointAt(0)));
        int lastWord = displayName.lastIndexOf(' ') + 1;
        if (lastWord > 0) {
            letters.appendCodePoint(Character.toUpperCase(displayName.codePointAt(lastWord)));
        }
        initials.setText(letters);
        String email = field(profile, "email");
        String phone = field(profile, "phoneNumber");
        showOptional(contact, email.isEmpty() ? phone : phone.isEmpty() ? email : email + "\n" + phone);
        showOptional(bio, field(profile, "bio"));
    }

    private static String field(JSONObject profile, String key) {
        Object value = profile.opt(key);
        return value instanceof String ? ((String) value).strip() : "";
    }

    private static void showOptional(TextView view, String text) {
        view.setText(text);
        view.setVisibility(text.isEmpty() ? View.GONE : View.VISIBLE);
    }

    @Override
    protected void onConversationChanged(long ignored) {}
}
