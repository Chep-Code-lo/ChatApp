package com.example.chatapp.auth.profile;

import com.example.chatapp.auth.AuthValidator;

import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.widget.EditText;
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
    private final ActivityResultLauncher<Intent> picker = registerForActivityResult(
            new StartActivityForResult(), result -> {
                if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
                Uri uri = result.getData().getData();
                if (uri != null && "content".equals(uri.getScheme())) display(uri);
            });

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setup(R.layout.auth_activity_edit_profile, R.string.auth_edit_title);
        name = findViewById(R.id.authName);
        bio = findViewById(R.id.authBio);
        name.setText(getIntent().getStringExtra("name"));
        bio.setText(getIntent().getStringExtra("bio"));
        display(state == null ? original() : state.getParcelable("photo", Uri.class));
        findViewById(R.id.authChangePhotoButton).setOnClickListener(v ->
                picker.launch(new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")));
        findViewById(R.id.authRemovePhotoButton).setOnClickListener(v -> display(null));
        findViewById(R.id.authSaveProfileButton).setOnClickListener(v -> {
            String value = name.getText().toString().strip();
            if (!AuthValidator.validName(value)) {
                ((TextInputLayout) findViewById(R.id.authNameLayout)).setError(
                        getString(R.string.auth_register_name_error));
                name.requestFocus();
                return;
            }
            setResult(RESULT_OK, new Intent().putExtra("name", value)
                    .putExtra("bio", bio.getText().toString()).putExtra("photo", photo));
            finish();
        });
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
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

    private Uri original() { return getIntent().getParcelableExtra("photo", Uri.class); }

    private boolean unchanged() {
        return Objects.equals(original(), photo)
                && name.getText().toString().equals(Objects.toString(getIntent().getStringExtra("name"), ""))
                && bio.getText().toString().equals(Objects.toString(getIntent().getStringExtra("bio"), ""));
    }

    private void display(Uri uri) {
        photo = uri;
        avatar(name.getText().toString(), photo);
        findViewById(R.id.authRemovePhotoButton).setEnabled(photo != null);
    }

    @Override void onPhotoError() { display(null); }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putParcelable("photo", photo);
        super.onSaveInstanceState(out);
    }
}
