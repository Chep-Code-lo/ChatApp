package com.example.chatapp.auth.profile;

import com.example.chatapp.auth.AuthValidator;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import android.view.View;
import androidx.lifecycle.ViewModelProvider;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult;
import com.example.chatapp.R;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import java.util.Objects;

public class EditProfileActivity extends AccountScreen {
    private EditText name, bio;
    private Uri photo;
    private AccountWork work;
    private long avatarId;
    private boolean removed;
    private TextView save;
    private final ActivityResultLauncher<Intent> picker = registerForActivityResult(
            new StartActivityForResult(), result -> {
                if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
                Uri uri = result.getData().getData();
                if (uri != null && "content".equals(uri.getScheme())) display(uri);
            });

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        work = new ViewModelProvider(this).get(AccountWork.class);
        if (!work.active()) { finish(); return; }
        setup(R.layout.auth_activity_edit_profile, R.string.auth_edit_title);
        TextInputLayout nameLayout = findViewById(R.id.authNameLayout);
        name = findViewById(R.id.authName);
        bio = findViewById(R.id.authBio);
        name.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable value) { nameLayout.setError(null); }
        });
        name.setText(getIntent().getStringExtra("name"));
        bio.setText(getIntent().getStringExtra("bio"));
        save = findViewById(R.id.authSaveProfileButton);
        avatarId = getIntent().getLongExtra("avatarId", 0);
        removed = state != null && state.getBoolean("removed");
        display(state == null ? null : state.getParcelable("photo", Uri.class));
        work.thumbnail.observe(this, bitmap -> {
            if (bitmap != null && photo == null && !removed && work.active()) {
                ImageView image = findViewById(R.id.authAvatarImage);
                image.setImageBitmap(bitmap);
                image.setVisibility(View.VISIBLE);
            }
        });
        work.loadAvatar(avatarId);
        work.bytes.observe(this, count -> {
            if (work.busy()) save.setText(getString(R.string.auth_upload_progress, (count + 1023) / 1024));
        });
        work.result.observe(this, result -> {
            if (result == null) return;
            if (!work.active()) { finish(); return; }
            work.consume();
            render();
            if (result.error != 0) {
                Toast.makeText(this, result.error, Toast.LENGTH_LONG).show();
                return;
            }
            Toast.makeText(this, R.string.auth_saved, Toast.LENGTH_SHORT).show();
            setResult(RESULT_OK);
            finish();
        });
        findViewById(R.id.authChangePhotoButton).setOnClickListener(v ->
                picker.launch(new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")));
        findViewById(R.id.authRemovePhotoButton).setOnClickListener(v -> {
            removed = avatarId > 0;
            display(null);
        });
        findViewById(R.id.authSaveProfileButton).setOnClickListener(v -> {
            String value = name.getText().toString().strip();
            if (!AuthValidator.validName(value)) {
                nameLayout.setError(getString(R.string.auth_register_name_error));
                name.requestFocus();
                return;
            }
            if (!work.active()) { finish(); return; }
            if (unchanged()) { finish(); return; }
            work.save(value, bio.getText().toString(), textChanged(), photo, removed);
            render();
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (work.busy()) {
                    new MaterialAlertDialogBuilder(EditProfileActivity.this)
                            .setMessage(R.string.auth_cancel_save)
                            .setNegativeButton(R.string.common_cancel, null)
                            .setPositiveButton(R.string.auth_discard_confirm, (dialog, which) -> finish()).show();
                    return;
                }
                if (unchanged()) {
                    finish();
                    return;
                }
                new MaterialAlertDialogBuilder(EditProfileActivity.this)
                        .setTitle(R.string.auth_discard_title).setMessage(R.string.auth_discard_body)
                        .setNegativeButton(R.string.common_cancel, null)
                        .setPositiveButton(R.string.auth_discard_confirm, (dialog, which) -> finish()).show();
            }
        });
    }

    private void render() {
        boolean ready = !work.busy();
        name.setEnabled(ready);
        bio.setEnabled(ready);
        save.setEnabled(ready);
        save.setText(ready ? R.string.auth_save_profile : R.string.auth_account_wait);
        findViewById(R.id.authChangePhotoButton).setEnabled(ready);
        findViewById(R.id.authRemovePhotoButton).setEnabled(ready && (photo != null || avatarId > 0 && !removed));
    }

    private boolean unchanged() {
        return !removed && photo == null && !textChanged();
    }

    private boolean textChanged() {
        return !name.getText().toString().equals(Objects.toString(getIntent().getStringExtra("name"), ""))
                || !bio.getText().toString().equals(Objects.toString(getIntent().getStringExtra("bio"), ""));
    }

    private void display(Uri uri) {
        photo = uri;
        if (photo != null) removed = false;
        avatar(name.getText().toString(), photo);
        render();
    }

    @Override void onPhotoError() {
        display(null);
        if (work.thumbnail.getValue() != null) {
            ImageView image = findViewById(R.id.authAvatarImage);
            image.setImageBitmap(work.thumbnail.getValue());
            image.setVisibility(View.VISIBLE);
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putParcelable("photo", photo);
        out.putBoolean("removed", removed);
        super.onSaveInstanceState(out);
    }
}
