package com.example.chatapp.chat;

import androidx.appcompat.app.AlertDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import androidx.lifecycle.ViewModelProvider;
import com.example.chatapp.R;
import com.example.chatapp.chat.VoiceDraftModel.Phase;

final class ChatVoiceComposer {
    private final ChatConversationActivity activity;
    private final String path;
    private final VoicePlayback playback;
    private final boolean sharedMedia;
    private final VoiceDraftModel model;
    private AlertDialog voiceDialog;
    private Phase shown;

    ChatVoiceComposer(ChatConversationActivity activity, String path) {
        this.activity = activity;
        this.path = path;
        sharedMedia = activity.getResources().getBoolean(R.bool.chat_shared_voice_enabled);
        playback = new VoicePlayback(activity, activity.main);
        model = new ViewModelProvider(activity).get(VoiceDraftModel.class);
        model.bind(activity.sessionIdentity(), path, sharedMedia);
        model.phase.observe(activity, phase -> render());
        model.progress.observe(activity, percent -> {
            if (shown == Phase.UPLOADING && voiceDialog != null) {
                voiceDialog.setMessage(activity.getString(R.string.chat_voice_progress, percent));
            }
        });
        activity.getLifecycle().addObserver((LifecycleEventObserver) (owner, event) -> {
            if (event == Lifecycle.Event.ON_RESUME) render();
        });
    }

    boolean isUploading() {
        return model.phase.getValue() == Phase.UPLOADING;
    }

    void onCallAudioChanged(boolean needsMicrophone) {
        if (!activity.calls.isActive()) {
            render();
            return;
        }
        hideDialog();
        playback.close();
        // Ringing alone does not take the microphone. Hand it over only after acceptance.
        if (needsMicrophone) model.finishRecording();
    }

    void stop() {
        hideDialog();
        playback.close();
        if (activity.isFinishing() || activity.sessionIdentity() == null
                || (!activity.isChangingConfigurations() && model.phase.getValue() == Phase.RECORDING)) {
            model.discard();
        }
    }

    void close() {
        // ViewModel.onCleared releases the draft on final exit, never on rotation.
        hideDialog();
        playback.close();
    }

    private boolean active() {
        return activity.foreground && !activity.isFinishing() && !activity.isDestroyed()
                && model.matches(activity.sessionIdentity(), path);
    }

    void record() {
        if (!active() || activity.calls.isActive() || isUploading()) return;
        if (model.phase.getValue() != Phase.IDLE) {
            render();
            return;
        }
        activity.withMicrophone(() -> {
            if (!active() || activity.calls.isActive()) return;
            playback.close();
            model.record(activity);
        });
    }

    private void render() {
        if (!active() || activity.calls.isActive()
                || !activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)) return;
        Phase phase = model.phase.getValue();
        if (shown == phase && voiceDialog != null) return;
        hideDialog();
        if (phase == Phase.SENT) {
            activity.onVoiceSent(model.takeReceipt());
        } else if (phase == Phase.RECORD_ERROR) {
            model.discard();
            activity.loadError();
        } else if (phase == Phase.UPLOADING) {
            shown = phase;
            voiceDialog = new MaterialAlertDialogBuilder(activity)
                    .setMessage(activity.getString(R.string.chat_voice_progress, model.progress.getValue()))
                    .setCancelable(false).show();
        } else if (phase != Phase.IDLE) {
            showDraft(phase, model.draft());
        }
    }

    private void showDraft(Phase phase, VoiceDraft draft) {
        AlertDialog.Builder builder = new MaterialAlertDialogBuilder(activity)
                .setNegativeButton(android.R.string.cancel, (dialog, button) -> {
                    if (dialog == voiceDialog) discardVoice();
                })
                .setOnCancelListener(dialog -> {
                    if (dialog == voiceDialog) discardVoice();
                });
        if (phase == Phase.RECORDING) {
            builder.setTitle(R.string.chat_voice_message)
                    .setMessage(activity.getString(R.string.chat_voice_recording, VoicePlayback.duration(draft.elapsed())))
                    .setPositiveButton(R.string.chat_voice_stop, (dialog, button) -> {
                        if (dialog == voiceDialog) model.finishRecording();
                    });
        } else {
            if (phase == Phase.REVIEW) {
                builder.setTitle(R.string.chat_voice_message).setMessage(R.string.media_record_stopped)
                        .setNeutralButton(R.string.media_play, null);
            } else {
                builder.setMessage(R.string.chat_message_failed);
            }
            builder.setPositiveButton(phase == Phase.REVIEW ? R.string.chat_send : R.string.chat_voice_retry,
                    (dialog, button) -> {
                        if (dialog != voiceDialog || !active() || activity.calls.isActive()) return;
                        playback.close();
                        model.upload(activity.session);
                    });
        }
        shown = phase;
        AlertDialog dialog = builder.show();
        voiceDialog = dialog;
        if (phase == Phase.RECORDING) {
            activity.main.post(recordingClock);
        } else if (phase == Phase.REVIEW) {
            // Leave review open underneath the player so Back returns to the draft.
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
                if (voiceDialog == dialog && model.draft() == draft && active() && !activity.calls.isActive()) {
                    playback.openDraft(draft.file);
                }
            });
        }
    }

    private final Runnable recordingClock = new Runnable() {
        @Override public void run() {
            VoiceDraft draft = model.draft();
            if (draft == null || !draft.recording() || shown != Phase.RECORDING || !active()) return;
            voiceDialog.setMessage(activity.getString(R.string.chat_voice_recording, VoicePlayback.duration(draft.elapsed())));
            activity.main.postDelayed(this, 250);
        }
    };

    private void hideDialog() {
        activity.main.removeCallbacks(recordingClock);
        if (voiceDialog != null) {
            voiceDialog.dismiss();
            voiceDialog = null;
        }
        shown = null;
    }

    private void discardVoice() {
        playback.close();
        model.discard();
    }

    void play(long message, String fileId, boolean group) {
        if (message <= 0 || !active() || activity.calls.isActive() || model.draft() != null) {
            return;
        }
        try {
            playback.open(group || (sharedMedia && fileId != null)
                    ? activity.session.data.voiceContent(fileId)
                    : activity.session.data.audio(path + "/messages/" + message + "/audio"));
        } catch (Exception failure) {
            activity.loadError();
        }
    }
}
