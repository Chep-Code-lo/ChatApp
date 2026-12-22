package com.example.chatapp.media;

import android.content.Context;
import android.net.Uri;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.example.chatapp.R;
import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Per-dialog state. Only the opaque login identity survives rotation, never an Activity or token. */
public final class MediaPickerState extends ViewModel {
    enum Phase { CHOOSE, PICKING, PREPARING, READY, UPLOADING, RETRY, REJECTED, COMPLETE, CLOSED }

    final MutableLiveData<Phase> phase = new MutableLiveData<>(Phase.CHOOSE);
    final MutableLiveData<Integer> progress = new MutableLiveData<>(0);
    MediaSelection selection;
    int error;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private volatile CancellationSignal preparation;
    private Object identity;
    private long accountId, conversationId;
    private MediaUpload upload;
    private String fileId;
    // Accessed only on the serial worker, so cleanup also covers a result waiting on the main queue.
    private MediaSelection snapshot;

    void start(Object identity, long account, long conversation) {
        if (this.identity != null || phase.getValue() != Phase.CHOOSE) return;
        this.identity = identity;
        accountId = account;
        conversationId = conversation;
    }

    boolean matches(Object owner, long account, long conversation) {
        return owner != null && identity == owner && accountId == account && conversationId == conversation
                && phase.getValue() != Phase.CLOSED;
    }

    boolean picking() {
        if (phase.getValue() != Phase.CHOOSE) return false;
        error = 0;
        phase.setValue(Phase.PICKING);
        return phase.getValue() == Phase.PICKING;
    }

    void pickerClosed(int message) {
        if (phase.getValue() != Phase.PICKING) return;
        error = message;
        phase.setValue(Phase.CHOOSE);
    }

    void prepare(Context app, Uri uri, boolean visual, MediaFileSource files) {
        if (phase.getValue() != Phase.PICKING) return;
        if (uri == null) {
            pickerClosed(0);
            return;
        }
        CancellationSignal signal = new CancellationSignal();
        preparation = signal;
        worker.execute(() -> {
            try {
                MediaSelection item = MediaSelection.prepare(app, uri, visual, signal,
                        () -> preparation != signal || !files.active(accountId));
                snapshot = item;
                main.post(() -> {
                    if (preparation != signal) return;
                    preparation = null;
                    selection = item;
                    phase.setValue(Phase.READY);
                });
            } catch (MediaSelection.Invalid invalid) {
                failedSelection(signal, invalid.tooLarge ? R.string.media_upload_too_large : R.string.media_upload_invalid);
            } catch (IOException | RuntimeException unreadable) {
                failedSelection(signal, R.string.media_unavailable);
            }
        });
        phase.setValue(Phase.PREPARING);
    }

    private void failedSelection(CancellationSignal signal, int message) {
        main.post(() -> {
            if (preparation != signal) return;
            preparation = null;
            error = message;
            phase.setValue(Phase.CHOOSE);
        });
    }

    void upload(MediaFileSource files) {
        Phase current = phase.getValue();
        if ((current != Phase.READY && current != Phase.RETRY) || !files.active(accountId)) return;
        MediaSelection item = selection;
        MediaUpload attempt = new MediaUpload(files);
        upload = attempt;
        error = 0;
        progress.setValue(0);
        worker.execute(() -> {
            try {
                String id = attempt.execute(item.file, item.name, item.mime, item.kind, percent ->
                        main.post(() -> {
                            if (upload == attempt) progress.setValue(percent);
                        }));
                main.post(() -> {
                    if (upload != attempt) return;
                    upload = null;
                    fileId = id;
                    phase.setValue(Phase.COMPLETE);
                });
            } catch (IOException | RuntimeException failure) {
                MediaFileSource.HttpFailure http = failure instanceof MediaFileSource.HttpFailure
                        ? (MediaFileSource.HttpFailure) failure : null;
                main.post(() -> uploadFailed(attempt, http == null ? 0 : http.status, http == null ? "" : http.code));
            }
        });
        phase.setValue(Phase.UPLOADING);
    }

    private void uploadFailed(MediaUpload attempt, int status, String code) {
        if (upload != attempt) return;
        upload = null;
        switch (status) {
            case 401: error = R.string.media_preview_session; break;
            case 403: error = R.string.media_upload_denied; break;
            case 413: error = "STORAGE_QUOTA_EXCEEDED".equals(code)
                    ? R.string.storage_account_full : R.string.media_upload_too_large; break;
            case 507: error = R.string.storage_server_full; break;
            case 429: error = R.string.media_upload_busy; break;
            default: error = status >= 400 && status < 500 && status != 408
                    ? R.string.media_upload_invalid : R.string.media_upload_failed;
        }
        phase.setValue(status == 0 || status == 408 || status == 429 || status >= 500
                ? Phase.RETRY : Phase.REJECTED);
    }

    MediaPickerDialog.UploadedAttachment takeResult() {
        if (phase.getValue() != Phase.COMPLETE || fileId == null) return null;
        var result = new MediaPickerDialog.UploadedAttachment(accountId, conversationId, fileId, selection);
        close();
        return result;
    }

    void discard() {
        if (phase.getValue() == Phase.CLOSED || phase.getValue() == Phase.COMPLETE) return;
        release();
        phase.setValue(Phase.CHOOSE);
    }

    void close() {
        if (phase.getValue() == Phase.CLOSED) return;
        release();
        identity = null;
        phase.setValue(Phase.CLOSED);
        worker.shutdown();
    }

    private void release() {
        CancellationSignal signal = preparation;
        preparation = null;
        // A cloud provider can block the IO worker. Cancel its query/stream independently of that queue.
        if (signal != null) CompletableFuture.runAsync(signal::cancel);
        if (upload != null) upload.cancel();
        upload = null;
        selection = null;
        fileId = null;
        error = 0;
        worker.execute(() -> {
            if (snapshot != null) snapshot.close();
            snapshot = null;
        });
    }

    @Override protected void onCleared() {
        close();
    }
}
