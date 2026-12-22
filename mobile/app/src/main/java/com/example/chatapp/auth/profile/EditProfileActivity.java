package com.example.chatapp.auth.profile;

import com.example.chatapp.auth.AuthValidator;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult;
import androidx.activity.result.contract.ActivityResultContracts.TakePicture;
import androidx.core.content.FileProvider;
import androidx.lifecycle.ViewModelProvider;
import com.example.chatapp.R;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

public class EditProfileActivity extends AccountScreen {
    private EditText name, bio;
    private View avatarContainer;
    private long avatarId;
    private boolean removed;
    private Uri photo;
    private Uri pendingCapture;
    private AccountWork work;
    private TextView save;

    private final ActivityResultLauncher<Intent> picker = registerForActivityResult(
            new StartActivityForResult(), result -> {
                if (result.getResultCode() != RESULT_OK || result.getData() == null) return;
                Uri uri = result.getData().getData();
                if (uri != null && "content".equals(uri.getScheme())) display(uri);
            });

    private final ActivityResultLauncher<Uri> camera = registerForActivityResult(
            new TakePicture(), captured -> {
                Uri result = pendingCapture;
                pendingCapture = null;
                if (captured && result != null) {
                    display(result);
                } else {
                    deleteCapture(result);
                }
            });

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        work = new ViewModelProvider(this).get(AccountWork.class);
        if (!work.active()) { finish(); return; }
        setup(R.layout.auth_activity_edit_profile, R.string.auth_edit_title);
        TextInputLayout nameLayout = findViewById(R.id.authNameLayout);
        nameLayout.setLengthCounter(value -> Character.codePointCount(value, 0, value.length()));
        nameLayout.setCounterMaxLength(100);
        nameLayout.setCounterEnabled(true);
        avatarContainer = findViewById(R.id.authAvatarContainer);
        name = findViewById(R.id.authName);
        bio = findViewById(R.id.authBio);
        save = findViewById(R.id.authSaveProfileButton);
        avatarId = getIntent().getLongExtra("avatarId", 0);
        removed = state != null && state.getBoolean("removed");
        pendingCapture = state == null ? null : state.getParcelable("pendingCapture", Uri.class);
        name.setText(getIntent().getStringExtra("name"));
        bio.setText(getIntent().getStringExtra("bio"));
        name.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable value) {
                nameLayout.setError(null);
                if (!hasActivePhoto()) avatar(value.toString(), null);
            }
        });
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
        avatarContainer.setOnClickListener(v -> showPhotoOptions());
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

    private void showPhotoOptions() {
        if (work.busy()) return;
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        labels.add(getString(R.string.auth_change_photo));
        actions.add(() -> picker.launch(new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")));

        labels.add(getString(R.string.auth_take_photo));
        actions.add(this::launchCamera);

        if (hasActivePhoto()) {
            labels.add(getString(R.string.auth_delete_photo));
            actions.add(() -> {
                removed = avatarId > 0;
                display(null);
            });
        }

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.auth_photo_options_title)
                .setItems(labels.toArray(new String[0]), (dialog, which) -> actions.get(which).run())
                .show();
    }

    private static final String CAMERA = android.Manifest.permission.CAMERA;
    private final ActivityResultLauncher<String> permission = registerForActivityResult(
            new androidx.activity.result.contract.ActivityResultContracts.RequestPermission(), granted -> {
                if (granted) capture();
                else cameraDenied();
            });

    private void cameraDenied() {
        MaterialAlertDialogBuilder dialog = new MaterialAlertDialogBuilder(this)
                .setMessage(R.string.auth_camera_permission)
                .setNegativeButton(R.string.common_cancel, null)
                .setPositiveButton(R.string.auth_change_photo, (d, which) ->
                        picker.launch(new Intent(MediaStore.ACTION_PICK_IMAGES).setType("image/*")));
        if (!shouldShowRequestPermissionRationale(CAMERA)) {
            dialog.setNeutralButton(R.string.media_open_settings, (d, which) -> {
                try {
                    startActivity(new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:" + getPackageName())));
                } catch (ActivityNotFoundException | SecurityException unavailable) {
                    Toast.makeText(this, R.string.auth_camera_unavailable, Toast.LENGTH_LONG).show();
                }
            });
        }
        dialog.show();
    }

    private void launchCamera() {
        if (checkSelfPermission(CAMERA) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            permission.launch(CAMERA);
            return;
        }
        capture();
    }

    private void capture() {
        File target = null;
        try {
            File dir = new File(getCacheDir(), "auth_avatars");
            if (!dir.exists() && !dir.mkdirs()) throw new IOException("Cannot create cache dir");
            target = File.createTempFile("avatar_", ".jpg", dir);
            Uri uri = FileProvider.getUriForFile(this, getPackageName() + ".auth.fileprovider", target);
            deleteCapture(pendingCapture);
            pendingCapture = uri;
            camera.launch(uri);
        } catch (ActivityNotFoundException | SecurityException missing) {
            if (target != null) target.delete();
            pendingCapture = null;
            Toast.makeText(this, R.string.auth_camera_unavailable, Toast.LENGTH_LONG).show();
        } catch (IOException | IllegalArgumentException failure) {
            if (target != null) target.delete();
            pendingCapture = null;
            Toast.makeText(this, R.string.auth_photo_error, Toast.LENGTH_LONG).show();
        }
    }

    private boolean hasActivePhoto() {
        return photo != null || (avatarId > 0 && !removed);
    }

    private void render() {
        boolean ready = !work.busy();
        name.setEnabled(ready);
        bio.setEnabled(ready);
        save.setEnabled(ready);
        avatarContainer.setEnabled(ready);
        save.setText(ready ? R.string.auth_save_profile : R.string.auth_account_wait);
    }

    private boolean unchanged() {
        return photo == null && !removed && !textChanged();
    }

    private boolean textChanged() {
        return !name.getText().toString().equals(Objects.toString(getIntent().getStringExtra("name"), ""))
                || !bio.getText().toString().equals(Objects.toString(getIntent().getStringExtra("bio"), ""));
    }

    private void display(Uri uri) {
        if (photo != null && !photo.equals(uri)) deleteCapture(photo);
        photo = uri;
        if (uri != null) removed = false;
        avatar(name.getText().toString(), photo);
        render();
    }

    private void deleteCapture(Uri uri) {
        if (uri == null || !Objects.equals(uri.getAuthority(), getPackageName() + ".auth.fileprovider")) return;
        String fileName = uri.getLastPathSegment();
        if (fileName == null) return;
        File file = new File(new File(getCacheDir(), "auth_avatars"), fileName);
        if (file.exists()) file.delete();
    }

    @Override void onPhotoError() {
        display(null);
        if (work.thumbnail.getValue() != null && !removed) {
            ImageView image = findViewById(R.id.authAvatarImage);
            image.setImageBitmap(work.thumbnail.getValue());
            image.setVisibility(View.VISIBLE);
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putParcelable("photo", photo);
        out.putParcelable("pendingCapture", pendingCapture);
        out.putBoolean("removed", removed);
        super.onSaveInstanceState(out);
    }

    @Override protected void onDestroy() {
        if (!isChangingConfigurations()) {
            deleteCapture(pendingCapture);
            deleteCapture(photo);
        }
        super.onDestroy();
    }
}
