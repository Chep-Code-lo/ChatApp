package com.example.chatapp.auth.profile;

import android.graphics.ImageDecoder;
import android.net.Uri;
import android.view.View;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.example.chatapp.R;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.io.IOException;
import java.util.concurrent.*;

public abstract class AccountScreen extends AppCompatActivity {
    private int imageVersion;
    private final ThreadPoolExecutor images = new ThreadPoolExecutor(1, 1, 5, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), new ThreadPoolExecutor.DiscardOldestPolicy());

    protected final void setup(int layout, int title) {
        setContentView(layout);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.screenRoot), (v, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            v.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        ((TextView) findViewById(R.id.toolbarTitle)).setText(title);
        findViewById(R.id.backButton).setOnClickListener(v -> getOnBackPressedDispatcher().onBackPressed());
    }

    final void avatar(String name, Uri uri) {
        TextView initials = findViewById(R.id.authAvatarInitials);
        ImageView photo = findViewById(R.id.authAvatarImage);
        String value = name.strip();
        initials.setText(value.isEmpty() ? "Q" : value.substring(0, value.offsetByCodePoints(0, 1))
                .toUpperCase(java.util.Locale.getDefault()));
        photo.setVisibility(View.GONE);
        photo.setImageDrawable(null);
        int version = ++imageVersion;
        if (uri == null || !"content".equals(uri.getScheme())) return;
        images.execute(() -> {
            try {
                ImageDecoder.Source source = ImageDecoder.createSource(getContentResolver(), uri);
                android.graphics.Bitmap bitmap = ImageDecoder.decodeBitmap(source, (decoder, info, src) -> {
                    int edge = Math.max(info.getSize().getWidth(), info.getSize().getHeight());
                    decoder.setTargetSampleSize(Math.max(1, (edge + 511) / 512));
                });
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing() || imageVersion != version) return;
                    photo.setImageBitmap(bitmap);
                    photo.setVisibility(View.VISIBLE);
                });
            } catch (IOException | RuntimeException ex) {
                runOnUiThread(() -> {
                    if (isDestroyed() || isFinishing() || imageVersion != version) return;
                    onPhotoError();
                    new MaterialAlertDialogBuilder(this).setMessage(R.string.auth_photo_error)
                            .setPositiveButton(android.R.string.ok, null).show();
                });
            }
        });
    }

    void onPhotoError() {}

    @Override protected void onDestroy() {
        imageVersion++;
        images.shutdownNow();
        super.onDestroy();
    }
}
