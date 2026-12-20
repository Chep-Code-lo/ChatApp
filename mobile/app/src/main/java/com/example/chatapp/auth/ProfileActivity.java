package com.example.chatapp.auth;

import android.os.Bundle;
import android.content.Intent;
import android.widget.ImageView;
import androidx.lifecycle.ViewModelProvider;
import com.example.chatapp.auth.password.ChangePasswordActivity;
import com.example.chatapp.auth.profile.AccountApi;
import com.example.chatapp.auth.profile.AccountWork;
import com.example.chatapp.auth.profile.EditProfileActivity;
import com.example.chatapp.auth.profile.SettingsActivity;
import android.view.View;
import android.widget.CompoundButton;
import android.widget.TextView;
import android.widget.Toast;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.example.chatapp.R;
import com.example.chatapp.chat.ChatActivity;
import com.example.chatapp.core.push.NotificationPreviews;
import com.example.chatapp.core.storage.AndroidSessions;
import com.example.chatapp.core.storage.AuthSessionManager;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.io.IOException;
import org.json.JSONObject;

public final class ProfileActivity extends ChatActivity {
    private TextView name, initials, contact, bio;
    private View retry;
    private boolean loading;
    private long avatarId;
    private ImageView avatar;
    private View edit;
    private CompoundButton theme;
    private AccountWork preferences;
    private AccountApi profileApi;
    private AccountWork coverWork;
    private TextView coverButton;
    private long coverId;
    private int coverRevision;
    private final androidx.activity.result.ActivityResultLauncher<String> coverPicker =
            registerForActivityResult(new androidx.activity.result.contract.ActivityResultContracts.GetContent(),
                    uri -> {
                        if (uri != null && "content".equals(uri.getScheme()) && sessionIdentity() != null
                                && coverWork.active() && !coverWork.busy()) {
                            coverWork.saveCover(uri);
                            renderCoverButton();
                        }
                    });
    private boolean syncing;

    @Override
    protected boolean usesDirectEvents() {
        return false;
    }

    @Override
    protected void showInitialScreen(Bundle state) {
        setContentView(R.layout.auth_activity_profile);
        View root = findViewById(R.id.screenRoot);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        ViewCompat.requestApplyInsets(root);
        this.<TextView>findViewById(R.id.toolbarTitle).setText(R.string.auth_profile_title);
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
        name = findViewById(R.id.authProfileName);
        initials = findViewById(R.id.authAvatarInitials);
        contact = findViewById(R.id.authProfileEmail);
        bio = findViewById(R.id.authProfileBio);
        retry = findViewById(R.id.authProfileRetry);
        retry.setOnClickListener(view -> refresh());

        avatar = findViewById(R.id.authAvatarImage);
        edit = findViewById(R.id.authEditProfileButton);
        edit.setEnabled(false);
        edit.setOnClickListener(v -> startActivity(new Intent(this, EditProfileActivity.class)
                .putExtra("name", name.getText().toString())
                .putExtra("bio", bio.getText().toString()).putExtra("avatarId", avatarId)));
        findViewById(R.id.authSettingsButton).setOnClickListener(v ->
                startActivity(new Intent(this, SettingsActivity.class)));
        findViewById(R.id.authChangePasswordButton).setOnClickListener(v ->
                startActivity(new Intent(this, ChangePasswordActivity.class)));
        AuthSessionManager.Handle owner = AndroidSessions.get(this).currentHandle();
        if (owner != null && owner.accountId == accountId())
            profileApi = new AccountApi(AndroidSessions.get(this), owner);
        findViewById(R.id.authLogoutButton).setOnClickListener(button ->
                new MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.auth_logout_title)
                        .setMessage(R.string.auth_logout_body)
                        .setNegativeButton(R.string.common_cancel, null)
                        .setPositiveButton(R.string.auth_logout, (dialog, which) -> {
                            if (sessionIdentity() == null || isFinishing() || isDestroyed()) return;
                            if (owner == null || owner.accountId != accountId()
                                    || !LoginActivity.appServices.signOut(getApplicationContext(), owner)) {
                                Toast.makeText(this, R.string.auth_logout_failed, Toast.LENGTH_LONG).show();
                            }
                        }).show());
        CompoundButton previews = findViewById(R.id.notificationPreviews);
        long account = accountId();
        previews.setChecked(NotificationPreviews.enabled(this, account));
        previews.setOnCheckedChangeListener((button, enabled) -> {
            if (sessionIdentity() != null && account == accountId()) {
                NotificationPreviews.setEnabled(this, account, enabled);
            }
        });
        theme = findViewById(R.id.authDarkMode);
        theme.setSaveEnabled(false);
        LoginActivity.appServices.cancelInitialSettings();
        preferences = new ViewModelProvider(this).get(AccountWork.class);
        coverWork = new ViewModelProvider(this).get("profile.cover", AccountWork.class);
        coverButton = findViewById(R.id.profileCoverAction);
        coverButton.setOnClickListener(view -> chooseCover());
        coverWork.result.observe(this, result -> {
            if (result == null || !coverWork.active() || sessionIdentity() == null) return;
            coverWork.consume();
            if (result.error == 0) {
                coverRevision++;
                coverId = coverFile(result.data);
                bindCover(coverId);
            }
            renderCoverButton();
            Toast.makeText(this, result.error == 0 ? R.string.auth_saved : result.error, Toast.LENGTH_LONG).show();
        });
        syncTheme();
        theme.setOnCheckedChangeListener((button, dark) -> {
            if (syncing || preferences.busy() || !preferences.active()) return;
            button.setEnabled(false);
            preferences.start(api -> api.settings(dark ? "DARK" : "LIGHT", null, null));
        });
        preferences.result.observe(this, result -> {
            if (result == null || !preferences.active() || sessionIdentity() == null) return;
            preferences.consume();
            if (result.error == 0) SettingsActivity.apply(result.data);
            else Toast.makeText(this, result.error, Toast.LENGTH_LONG).show();
            syncTheme();
        });
    }

    @Override protected void onDestroy() {
        if (profileApi != null) profileApi.cancel();
        super.onDestroy();
    }

    private static long coverFile(JSONObject profile) {
        try { return Math.max(0, Long.parseLong(profile.optString("coverFileId"))); }
        catch (NumberFormatException absent) { return 0; }
    }

    private void chooseCover() {
        if (coverWork.busy() || !coverWork.active() || sessionIdentity() == null) return;
        if (coverId == 0) {
            coverPicker.launch("image/*");
            return;
        }
        new MaterialAlertDialogBuilder(this).setTitle(R.string.profile_cover)
                .setItems(new String[]{getString(R.string.auth_change_photo), getString(R.string.profile_remove_cover)},
                        (dialog, which) -> {
                            if (which == 0) coverPicker.launch("image/*");
                            else new MaterialAlertDialogBuilder(this)
                                    .setTitle(R.string.profile_remove_cover)
                                    .setNegativeButton(R.string.common_cancel, null)
                                    .setPositiveButton(R.string.voice_delete, (confirm, action) -> {
                                        if (sessionIdentity() == null || coverWork.busy()) return;
                                        coverWork.saveCover(null);
                                        renderCoverButton();
                                    }).show();
                        }).show();
    }

    private void renderCoverButton() {
        coverButton.setVisibility(coverWork.active() ? View.VISIBLE : View.GONE);
        coverButton.setEnabled(!loading && !coverWork.busy() && edit.isEnabled());
        coverButton.setText(coverWork.busy() ? R.string.group_contact_processing
                : coverId > 0 ? R.string.profile_edit_cover : R.string.profile_add_cover);
    }

    private void syncTheme() {
        syncing = true;
        theme.setChecked(getResources().getConfiguration().isNightModeActive());
        theme.setEnabled(preferences.active() && !preferences.busy());
        syncing = false;
    }

    @Override
    protected void refresh() {
        if (loading) return;
        if (preferences.active() && !preferences.busy()) {
            preferences.start(AccountApi::settings);
            theme.setEnabled(false);
        }
        loading = true;
        int revision = coverRevision;
        edit.setEnabled(false);
        renderCoverButton();
        avatar.setVisibility(View.GONE);
        avatar.setImageDrawable(null);
        retry.setVisibility(View.GONE);
        name.setText(R.string.auth_profile_loading);
        initials.setText(null);
        showOptional(contact, "");
        showOptional(bio, "");
        run(() -> {
            JSONObject profile = profileApi == null ? get("/users/me") : profileApi.profile();
            if (profile == null || !Long.toString(accountId()).equals(profile.opt("userId"))
                    || field(profile, "displayName").isEmpty()) {
                throw new IOException("Invalid profile for current session");
            }
            return profile;
        }, profile -> {
            if (revision == coverRevision) {
                coverId = coverFile(profile);
                bindCover(coverId);
            }
            bindProfile(profile);
            renderCoverButton();
        }, () -> {
            loading = false;
            name.setText(R.string.auth_profile_load_failed);
            retry.setVisibility(View.VISIBLE);
        });
    }

    private void bindProfile(JSONObject profile) {
        loading = false;
        String displayName = field(profile, "displayName");
        name.setText(displayName);
        edit.setEnabled(true);
        avatarId = profile.optLong("avatarFileId", 0);
        long id = avatarId;
        if (id > 0) run(() -> AccountWork.decode(imageThumbnail(id)), bitmap -> {
            if (id != avatarId || bitmap == null || loading) return;
            avatar.setImageBitmap(bitmap);
            avatar.setVisibility(View.VISIBLE);
        }, () -> avatar.setVisibility(View.GONE));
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
