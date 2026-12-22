package com.example.chatapp.chat;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.example.chatapp.R;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** Owns one recording and its send attempt across recreation of the conversation screen. */
public final class VoiceDraftModel extends ViewModel {
    enum Phase { IDLE, RECORDING, REVIEW, UPLOADING, RETRY, BLOCKED, SENT, RECORD_ERROR }

    final MutableLiveData<Phase> phase = new MutableLiveData<>(Phase.IDLE);
    final MutableLiveData<Integer> progress = new MutableLiveData<>(0);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Runnable timeLimit = this::finishRecording;
    private Object owner;
    private String path;
    private boolean shared;
    private volatile VoiceDraft draft;
    private JSONObject receipt;
    int failureLabel;

    void bind(Object identity, String room, boolean sharedMedia) {
        if (identity != owner || !room.equals(path) || sharedMedia != shared) {
            discard();
            owner = identity;
            path = room;
            shared = sharedMedia;
        }
    }

    boolean matches(Object identity, String room) {
        return identity != null && owner == identity && room.equals(path);
    }

    VoiceDraft draft() {
        return draft;
    }

    void record(Context context) {
        if (phase.getValue() != Phase.IDLE) return;
        try {
            draft = new VoiceDraft(context.getApplicationContext(), shared);
        } catch (IOException | RuntimeException failure) {
            recordingFailed();
            return;
        }
        // The activity's clock is detached during rotation. Keep the safety stop here.
        main.postDelayed(timeLimit, VoiceTransfer.MAX_DURATION_MS - 2_000);
        phase.setValue(Phase.RECORDING);
    }

    void finishRecording() {
        if (phase.getValue() != Phase.RECORDING) return;
        main.removeCallbacks(timeLimit);
        try {
            draft.finish();
        } catch (RuntimeException failure) {
            recordingFailed();
            return;
        }
        phase.setValue(Phase.REVIEW);
    }

    private void recordingFailed() {
        releaseDraft();
        phase.setValue(Phase.RECORD_ERROR);
    }

    void upload(ChatActivity.Session session) {
        Phase current = phase.getValue();
        if ((current != Phase.REVIEW && current != Phase.RETRY)
                || !session.isActive() || session.identity != owner) return;
        VoiceDraft item = draft;
        String room = path;
        boolean sharedMedia = shared;
        progress.setValue(0);
        phase.setValue(Phase.UPLOADING);
        worker.execute(() -> {
            long length = Math.max(1, item.file.length());
            int[] previous = {0};
            try {
                JSONObject saved = item.send.send(session.data, session.user, room, sharedMedia, item.file, bytes -> {
                    int percent = (int) Math.min(100, 100 * bytes / length);
                    if (percent <= previous[0]) return;
                    previous[0] = percent;
                    main.post(() -> {
                        if (draft == item && session.isActive()) progress.setValue(percent);
                    });
                }, () -> draft == item && session.isActive());
                main.post(() -> complete(item, session, saved));
            } catch (Exception failure) {
                main.post(() -> {
                    if (draft != item) return;
                    if (!session.isActive()) { discard(); return; }
                    int status = ChatActivity.httpStatus(failure);
                    boolean retryable = status == 0 || status == 408 || status == 429 || status >= 500
                            || "VOICE_UPLOAD_MISSING".equals(ChatActivity.apiErrorCode(failure));
                    failureLabel = "STORAGE_QUOTA_EXCEEDED".equals(ChatActivity.apiErrorCode(failure))
                            ? R.string.storage_account_full
                            : status == 507 ? R.string.storage_server_full
                            : "GROUP_CLOSED".equals(ChatActivity.apiErrorCode(failure))
                            ? R.string.group_members_closed
                            : status == 403 || status == 404 ? R.string.chat_permission_denied
                            : R.string.chat_message_failed;
                    phase.setValue(retryable ? Phase.RETRY : Phase.BLOCKED);
                });
            }
        });
    }

    private void complete(VoiceDraft item, ChatActivity.Session session, JSONObject saved) {
        if (draft != item) return;
        if (!session.isActive()) {
            discard();
        } else {
            releaseDraft();
            receipt = saved;
            phase.setValue(Phase.SENT);
        }
    }

    JSONObject takeReceipt() {
        JSONObject saved = receipt;
        discard();
        return saved;
    }

    void discard() {
        releaseDraft();
        receipt = null;
        phase.setValue(Phase.IDLE);
    }

    private void releaseDraft() {
        main.removeCallbacks(timeLimit);
        VoiceDraft item = draft;
        draft = null;
        if (item != null) item.close();
    }

    @Override protected void onCleared() {
        releaseDraft();
        receipt = null;
        worker.shutdownNow();
    }
}
