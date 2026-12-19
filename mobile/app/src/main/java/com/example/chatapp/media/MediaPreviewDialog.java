package com.example.chatapp.media;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatDialog;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import com.example.chatapp.R;
import com.example.chatapp.media.MediaGalleryState.Item;
import com.example.chatapp.media.MediaGalleryState.Kind;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A single gallery selection. No URL, token or cache path is passed through an Intent. */
public final class MediaPreviewDialog implements AutoCloseable {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final AppCompatDialog dialog;
    private final Context app;
    private final MediaFileSource source;
    private final Item item;
    private final View root, document, icon, kind;
    private final TextView hint, error, target;
    private final ImageView image;
    private final Button action;
    private MediaFileSource.Download active;
    private MediaPreviewPlayer player;
    private File playbackFile;
    private boolean closed;

    public static MediaPreviewDialog openMessage(Context context, MediaFileSource source, long messageId,
                                                 String fileId, String type, String name, String mime,
                                                 long size, String createdAt) {
        Item item = new Item(Long.toString(messageId), fileId, Kind.valueOf(type), name, size,
                null, java.time.Instant.parse(createdAt), mime, false);
        if (!MediaFileSource.supported(item.kind, item.mimeType) || item.kind == Kind.VOICE
                || size <= 0 || size > MediaTransfer.limit(item.kind, false)) {
            throw new IllegalArgumentException("Invalid message attachment");
        }
        MediaPreviewDialog preview = new MediaPreviewDialog(context, source, item);
        preview.show();
        return preview;
    }

    MediaPreviewDialog(Context context, MediaFileSource source, Item item) {
        this.source = source;
        this.item = item;
        app = context.getApplicationContext();
        dialog = new AppCompatDialog(context, R.style.Theme_ChatApp);
        root = LayoutInflater.from(dialog.getContext()).inflate(R.layout.media_activity_preview, null);
        dialog.setContentView(root);
        dialog.setOnDismissListener(ignored -> close());
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        root.findViewById(R.id.backButton).setOnClickListener(view -> close());
        root.findViewById(R.id.mediaPreviewSendButton).setVisibility(View.GONE);
        root.<TextView>findViewById(R.id.toolbarTitle).setText(R.string.media_preview_title);
        root.<TextView>findViewById(R.id.mediaPreviewName).setText(item.name);
        image = root.findViewById(R.id.mediaPreviewImage);
        image.setContentDescription(item.name);
        document = root.findViewById(R.id.mediaPreviewDocument);
        icon = root.findViewById(R.id.mediaPreviewKindIcon);
        kind = root.findViewById(R.id.mediaPreviewKindText);
        hint = root.findViewById(R.id.mediaPreviewHint);
        target = root.findViewById(R.id.mediaPreviewTarget);
        target.setVisibility(View.GONE);
        error = root.findViewById(R.id.mediaPreviewError);
        action = root.findViewById(R.id.mediaPreviewOpenButton);
        action.setVisibility(View.GONE);
    }

    void show() {
        dialog.show();
        Window window = dialog.getWindow();
        if (window != null) window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        if (item.kind == Kind.FILE && !item.mimeType.equals("application/pdf") && !item.mimeType.equals("text/plain")) {
            hint.setText(R.string.media_preview_file_hint);
            allowSave();
        } else {
            start(false);
        }
    }

    private void allowSave() {
        action.setVisibility(View.VISIBLE);
        action.setEnabled(true);
        action.setText(R.string.media_preview_save);
        action.setOnClickListener(view -> start(true));
    }

    private void start(boolean save) {
        if (closed || active != null) return;
        error.setVisibility(View.GONE);
        if (save) {
            action.setText(R.string.media_preview_saving);
            action.setEnabled(false);
        } else {
            action.setVisibility(View.GONE);
            icon.setVisibility(View.GONE);
            kind.setVisibility(View.GONE);
            hint.setText(R.string.media_preview_loading);
        }
        MediaFileSource.Download task = source.new Download();
        active = task;
        worker.execute(() -> transfer(task, save));
    }

    private void transfer(MediaFileSource.Download task, boolean save) {
        File file = null;
        try {
            // Saving is a new access check even when a private preview was already downloaded.
            file = task.fetch(app.getCacheDir(), item, false);
            if (save) {
                MediaPreviewContent.save(app.getContentResolver(), file, item, task::cancelled);
                main.post(() -> {
                    if (!finish(task)) return;
                    action.setText(R.string.media_preview_saved);
                });
                return;
            }
            if (item.kind == Kind.VIDEO || item.kind == Kind.VOICE) {
                File playable = file;
                if (main.post(() -> showPlayer(task, playable))) file = null;
            } else if (item.mimeType.equals("text/plain")) {
                String text = MediaPreviewContent.excerpt(file);
                main.post(() -> {
                    if (!finish(task)) return;
                    hint.setGravity(Gravity.START);
                    hint.setText(text);
                    target.setVisibility(View.VISIBLE);
                    target.setText(R.string.media_preview_text_start);
                    allowSave();
                });
            } else {
                boolean pdf = item.mimeType.equals("application/pdf");
                Bitmap decoded = pdf ? MediaPreviewContent.firstPage(file) : MediaPreviewContent.image(file, 2048);
                main.post(() -> {
                    if (!finish(task)) return;
                    document.setVisibility(View.GONE);
                    image.setImageBitmap(decoded);
                    image.setVisibility(View.VISIBLE);
                    if (pdf) {
                        target.setVisibility(View.VISIBLE);
                        target.setText(R.string.media_preview_pdf_first);
                    }
                    allowSave();
                });
            }
        } catch (IOException | RuntimeException failure) {
            boolean decodedFileAvailable = file != null && !save;
            main.post(() -> failed(task, failure, save, decodedFileAvailable));
        } finally {
            if (file != null) file.delete();
        }
    }

    private boolean finish(MediaFileSource.Download task) {
        if (closed || active != task || !dialog.isShowing()) return false;
        active = null;
        if (task.cancelled()) {
            close();
            return false;
        }
        return true;
    }

    private void showPlayer(MediaFileSource.Download task, File file) {
        if (!finish(task)) {
            file.delete();
            return;
        }
        playbackFile = file;
        boolean video = item.kind == Kind.VIDEO;
        if (video) document.setVisibility(View.GONE);
        else {
            icon.setVisibility(View.VISIBLE);
            ((ImageView) icon).setImageResource(R.drawable.lucide_mic);
        }
        allowSave();
        player = new MediaPreviewPlayer(root, this::unsupported);
        player.prepare(file, video);
    }

    private void unsupported() {
        releasePlayer();
        document.setVisibility(View.VISIBLE);
        hint.setText(R.string.media_preview_file_hint);
        allowSave();
    }

    private void failed(MediaFileSource.Download task, Exception failure, boolean save, boolean decoding) {
        if (!finish(task)) return;
        if (decoding) {
            unsupported();
            return;
        }
        int status = failure instanceof MediaFileSource.HttpFailure
                ? ((MediaFileSource.HttpFailure) failure).status : 0;
        if (status == 401 || status == 403 || status == 404) {
            releasePlayer();
            image.setImageDrawable(null);
            image.setVisibility(View.GONE);
            document.setVisibility(View.VISIBLE);
            target.setVisibility(View.GONE);
            action.setVisibility(View.GONE);
            hint.setText(status == 401 ? R.string.media_preview_session : R.string.media_preview_denied);
            return;
        }
        error.setVisibility(View.VISIBLE);
        error.setText(status == 416 ? R.string.media_preview_range
                : save ? R.string.media_preview_save_failed : R.string.media_preview_failed);
        if (save) allowSave();
        else {
            hint.setText(null);
            action.setVisibility(View.VISIBLE);
            action.setText(R.string.media_file_retry);
            action.setOnClickListener(view -> start(false));
        }
    }

    private void releasePlayer() {
        if (player != null) {
            player.close();
            player = null;
        }
        if (playbackFile != null) {
            playbackFile.delete();
            playbackFile = null;
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (active != null) active.cancel();
        worker.shutdownNow();
        releasePlayer();
        image.setImageDrawable(null);
        if (dialog.isShowing()) dialog.dismiss();
    }
}
