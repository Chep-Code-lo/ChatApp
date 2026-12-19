package com.example.chatapp.auth.profile;

import com.example.chatapp.auth.password.ChangePasswordActivity;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult;
import com.example.chatapp.R;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

public class ProfileActivity extends AccountScreen {
    private Bundle draft;
    private final ActivityResultLauncher<Intent> edit = registerForActivityResult(
            new StartActivityForResult(), result -> {
                if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
                Bundle changes = result.getData().getExtras();
                if (changes != null) draft.putAll(changes);
                render();
            });

    @Override protected void onCreate(Bundle saved) {
        super.onCreate(saved);
        draft = saved == null ? new Bundle() : saved.getBundle("draft");
        if (saved == null && getIntent().getExtras() != null) draft.putAll(getIntent().getExtras());
        setup(R.layout.auth_activity_profile, R.string.auth_profile_title);
        findViewById(R.id.authBottomBar).setVisibility(View.GONE);
        TextView note = findViewById(R.id.toolbarSubtitle);
        note.setText(R.string.auth_preview_note);
        note.setVisibility(View.VISIBLE);
        findViewById(R.id.authEditProfileButton).setOnClickListener(v ->
                edit.launch(new Intent(this, EditProfileActivity.class).putExtras(draft)));
        findViewById(R.id.authSettingsButton).setOnClickListener(v ->
                edit.launch(new Intent(this, SettingsActivity.class)
                        .putExtra("theme", draft.getInt("theme", -1))
                        .putExtra("language", draft.getInt("language", 0))
                        .putExtra("translation", draft.getInt("translation", 1))));
        findViewById(R.id.authChangePasswordButton).setOnClickListener(v ->
                startActivity(new Intent(this, ChangePasswordActivity.class)));
        findViewById(R.id.authLogoutButton).setOnClickListener(v ->
                new MaterialAlertDialogBuilder(this).setTitle(R.string.auth_logout_title)
                        .setMessage(R.string.auth_leave_note)
                        .setNegativeButton(R.string.common_cancel, null)
                        .setPositiveButton(R.string.auth_leave_preview, (dialog, which) -> finish()).show());
        render();
    }

    private void render() {
        String name = draft.getString("name", getString(R.string.auth_guest));
        String bio = draft.getString("bio", "");
        ((TextView) findViewById(R.id.authProfileName)).setText(name);
        ((TextView) findViewById(R.id.authProfileEmail)).setText(
                draft.getString("email", getString(R.string.auth_local_email)));
        ((TextView) findViewById(R.id.authProfileBio)).setText(
                bio.isBlank() ? getString(R.string.auth_no_bio) : bio);
        avatar(name, draft.getParcelable("photo", Uri.class));
        getDelegate().setLocalNightMode(draft.getInt("theme", -1));
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putBundle("draft", draft);
        super.onSaveInstanceState(out);
    }
}
