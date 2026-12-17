package com.example.chatapp.chat;

import androidx.appcompat.app.AlertDialog;
import com.example.chatapp.R;

final class ChatVoiceComposer {
    private final ChatConversationActivity activity;
    private final String path;
    private final VoicePlayback playback;
    private final boolean sharedMedia;
    private VoiceDraft voiceDraft;
    private AlertDialog voiceDialog;
    private boolean voiceUploading;

    ChatVoiceComposer(ChatConversationActivity activity, String path) {
        this.activity = activity;
        this.path = path;
        sharedMedia = activity.getResources().getBoolean(R.bool.chat_shared_voice_enabled);
        this.playback = new VoicePlayback(activity, activity.main);
    }

    boolean isUploading() {
        return voiceUploading;
    }

    void prepareForCall() {
        if (!voiceUploading) {
            discardVoice();
        }
        playback.close();
    }

    void stop() {
        playback.close();
        if (voiceDraft != null && voiceDraft.recording()) {
            discardVoice();
        }
    }

    void close() {
        playback.close();
        discardVoice();
    }

    void record() {
        if (voiceUploading || activity.calls.isActive()) {
            return;
        }
        if (voiceDraft != null) {
            reviewVoice();
            return;
        }
        activity.withMicrophone(() -> {
            if (voiceUploading || activity.calls.isActive()) {
                return;
            }
            discardVoice();
            playback.close();
            try {
                voiceDraft = new VoiceDraft(activity, sharedMedia);
                voiceDialog = new AlertDialog.Builder(activity).setTitle(R.string.chat_voice_message)
                        .setMessage(activity.getString(R.string.chat_voice_recording, "0:00"))
                        .setNegativeButton(android.R.string.cancel, (dialog, button) -> discardVoice())
                        .setPositiveButton(R.string.chat_voice_stop, (dialog, button) -> stopRecording()).create();
                voiceDialog.setOnCancelListener(dialog -> discardVoice());
                voiceDialog.show();
                activity.main.post(recordingClock);
            } catch (Exception failure) {
                discardVoice();
                activity.loadError();
            }
        });
    }

    private final Runnable recordingClock = new Runnable() {
        @Override public void run() {
            if (voiceDraft == null || !voiceDraft.recording() || voiceDialog == null) {
                return;
            }
            if (voiceDraft.elapsed() >= VoiceTransfer.MAX_DURATION_MS - 2_000) {
                stopRecording();
                return;
            }
            voiceDialog.setMessage(activity.getString(R.string.chat_voice_recording, VoicePlayback.duration(voiceDraft.elapsed())));
            activity.main.postDelayed(this, 250);
        }
    };

    private void stopRecording() {
        if (voiceDraft == null || !voiceDraft.recording()) {
            return;
        }
        activity.main.removeCallbacks(recordingClock);
        try {
            voiceDraft.finish();
            reviewVoice();
        } catch (RuntimeException failure) {
            discardVoice();
            activity.loadError();
        }
    }

    private void reviewVoice() {
        if (voiceDraft == null || voiceDraft.recording() || voiceUploading
                || !activity.foreground || activity.calls.isActive()) {
            return;
        }
        if (voiceDialog != null) {
            voiceDialog.dismiss();
        }
        VoiceDraft draft = voiceDraft;
        AlertDialog review = new AlertDialog.Builder(activity).setTitle(R.string.chat_voice_message)
                .setMessage(R.string.media_record_stopped)
                .setNeutralButton(R.string.media_play, null)
                .setNegativeButton(android.R.string.cancel, (dialog, button) -> {
                    if (dialog == voiceDialog && draft == voiceDraft) discardVoice();
                })
                .setPositiveButton(R.string.chat_send, (dialog, button) -> {
                    if (dialog == voiceDialog && draft == voiceDraft) uploadVoice();
                }).create();
        voiceDialog = review;
        review.setOnCancelListener(dialog -> {
            if (dialog == voiceDialog && draft == voiceDraft) discardVoice();
        });
        review.show();
        // Keep the review dialog open underneath the player so Back returns to the draft.
        review.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
            if (voiceDialog == review && voiceDraft == draft && !draft.recording()
                    && !voiceUploading && activity.foreground && !activity.calls.isActive()) {
                playback.openDraft(draft.file);
            }
        });
    }

    private void uploadVoice() {
        if (voiceDraft == null || voiceDraft.recording() || voiceUploading
                || !activity.foreground || activity.calls.isActive()) {
            return;
        }
        playback.close();
        VoiceDraft draft = voiceDraft;
        voiceUploading = true;
        long length = Math.max(1, draft.file.length());
        var progress = new AlertDialog.Builder(activity).setMessage(activity.getString(R.string.chat_voice_progress, 0))
                .setCancelable(false).create();
        voiceDialog = progress;
        progress.show();
        activity.run(() -> {
            int[] previous = {0};
            java.util.function.LongConsumer onProgress = uploaded -> {
                int percent = (int) Math.min(100, 100 * uploaded / length);
                if (percent <= previous[0]) {
                    return;
                }
                previous[0] = percent;
                activity.main.post(() -> {
                    if (voiceDialog == progress && progress.isShowing()) {
                        progress.setMessage(activity.getString(R.string.chat_voice_progress, percent));
                    }
                });
            };
            ChatData data = activity.session.data;
            org.json.JSONObject stored;
            if (sharedMedia) {
                String fileId = draft.send.uploadedFile(() -> data.uploadVoiceFile(draft.file, onProgress));
                stored = data.sendVoiceMessage(path, draft.send.clientId, fileId);
                if (stored == null || !fileId.equals(stored.getJSONArray("attachments")
                        .getJSONObject(0).getString("fileId"))) {
                    throw new IllegalStateException("Mismatched voice file");
                }
            } else {
                stored = data.upload(path + "/voice", draft.send.clientId, draft.file, onProgress);
            }
            if (stored == null || !draft.send.clientId.equals(stored.optString("clientMessageId"))
                    || stored.optLong("messageId") <= 0 || !"VOICE".equals(stored.optString("type"))
                    || !path.equals("/conversations/" + stored.optLong("conversationId"))) {
                throw new IllegalStateException("Mismatched voice acknowledgement");
            }
            return stored;
        }, saved -> {
            voiceUploading = false;
            discardVoice();
            activity.onVoiceSent(saved);
        }, () -> {
            voiceUploading = false;
            progress.dismiss();
            if (!activity.foreground || activity.calls.isActive()) {
                voiceDialog = null;
                return;
            }
            voiceDialog = new AlertDialog.Builder(activity).setMessage(R.string.chat_message_failed)
                    .setPositiveButton(R.string.chat_voice_retry, (dialog, button) -> uploadVoice())
                    .setOnCancelListener(dialog -> discardVoice())
                    .setNegativeButton(android.R.string.cancel, (dialog, button) -> discardVoice()).show();
        });
    }

    private void discardVoice() {
        activity.main.removeCallbacks(recordingClock);
        if (voiceDialog != null) {
            voiceDialog.dismiss();
            voiceDialog = null;
        }
        if (voiceDraft != null) {
            playback.close();
            voiceDraft.close();
            voiceDraft = null;
        }
    }

    void play(long message, String fileId, boolean group) {
        if (message <= 0 || !activity.foreground || activity.calls.isActive() || voiceDraft != null) {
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
