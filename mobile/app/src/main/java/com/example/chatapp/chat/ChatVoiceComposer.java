package com.example.chatapp.chat;

import android.app.Dialog;
import android.view.View;
import android.widget.TextView;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import okhttp3.Call;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import androidx.lifecycle.ViewModelProvider;
import com.example.chatapp.R;
import com.example.chatapp.chat.VoiceDraftModel.Phase;

final class ChatVoiceComposer implements MessageAdapter.VoicePlayer {
    private final ExecutorService decoder = Executors.newSingleThreadExecutor();
    private final VoiceTranscript transcript;
    private final boolean group;
    private final ChatConversationActivity activity;
    private final String path;
    private final VoicePlayback playback;
    private final boolean sharedMedia;
    private final VoiceDraftModel model;
    private Dialog voiceDialog;
    private View controls;
    private Phase shown;

    ChatVoiceComposer(ChatConversationActivity activity, String path, boolean group) {
        this.group = group;
        this.activity = activity;
        this.path = path;
        sharedMedia = activity.getResources().getBoolean(R.bool.chat_shared_voice_enabled);
        playback = new VoicePlayback(activity, activity.main, decoder);
        transcript = new VoiceTranscript(activity, decoder);
        model = new ViewModelProvider(activity).get(VoiceDraftModel.class);
        model.bind(activity.sessionIdentity(), path, sharedMedia);
        model.phase.observe(activity, phase -> render());
        model.progress.observe(activity, percent -> {
            if (shown == Phase.UPLOADING && voiceDialog != null) {
                ((androidx.appcompat.app.AlertDialog) voiceDialog).setMessage(activity.getString(R.string.chat_voice_progress, percent));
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
        transcript.close();
        playback.close();
        // Ringing alone does not take the microphone. Hand it over only after acceptance.
        if (needsMicrophone) model.finishRecording();
    }

    void stop() {
        hideDialog();
        transcript.close();
        playback.close();
        if (activity.isFinishing() || activity.sessionIdentity() == null
                || (!activity.isChangingConfigurations() && model.phase.getValue() == Phase.RECORDING)) {
            model.discard();
        }
    }

    void close() {
        // ViewModel.onCleared releases the draft on final exit, never on rotation.
        hideDialog();
        transcript.close();
        playback.close();
        decoder.shutdownNow();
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
            transcript.close();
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
        shown = phase;
        BottomSheetDialog sheet = new BottomSheetDialog(activity);
        sheet.setContentView(R.layout.chat_voice_sheet);
        View root = sheet.findViewById(R.id.voiceControls);
        controls = root;
        voiceDialog = sheet;
        sheet.setCanceledOnTouchOutside(false);
        sheet.setOnCancelListener(dialog -> {
            if (voiceDialog == sheet) discardVoice();
        });
        boolean recording = phase == Phase.RECORDING;
        TextView primary = root.findViewById(android.R.id.button1);
        TextView listen = root.findViewById(android.R.id.button3);
        root.<TextView>findViewById(R.id.voiceHeading).setText(recording ? R.string.voice_recording
                : phase == Phase.BLOCKED ? model.failureLabel
                : phase == Phase.RETRY ? R.string.chat_message_failed : R.string.chat_voice_message);
        primary.setVisibility(phase == Phase.BLOCKED ? View.GONE : View.VISIBLE);
        primary.setText(recording ? R.string.chat_voice_stop
                : phase == Phase.RETRY ? R.string.chat_voice_retry : R.string.chat_send);
        primary.setCompoundDrawablesWithIntrinsicBounds(0,
                recording ? R.drawable.voice_action_stop : R.drawable.voice_action_send, 0, 0);
        primary.setOnClickListener(view -> {
            if (voiceDialog != sheet || !active() || activity.calls.isActive()) return;
            if (recording) model.finishRecording();
            else {
                playback.close();
                model.upload(activity.session);
            }
        });
        root.findViewById(android.R.id.button2).setOnClickListener(v -> {
            if (voiceDialog == sheet) discardVoice();
        });
        listen.setEnabled(!recording);
        listen.setAlpha(recording ? .38f : 1f);
        listen.setOnClickListener(v -> {
            if (voiceDialog == sheet && model.draft() == draft && active() && !activity.calls.isActive()
                    && !playback.toggle(root)) playback.preview(root, draft.file);
        });
        sheet.show();
        sheet.getBehavior().setState(com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED);
        drawDraft(draft);
        if (recording) activity.main.postDelayed(recordingClock, 70);
    }

    private void drawDraft(VoiceDraft draft) {
        TextView time = controls.findViewById(android.R.id.message);
        String elapsed = VoicePlayback.duration(draft.elapsed());
        if (!elapsed.contentEquals(time.getText())) {
            time.setText(elapsed);
            if (draft.recording()) time.setContentDescription(activity.getString(R.string.chat_voice_recording, elapsed));
        }
        VoiceWaveform wave = controls.findViewById(R.id.voiceWave);
        wave.levels(draft.waveform(), draft.recording());
        wave.setProgress(draft.recording() ? 0 : wave.getMax());
    }

    private final Runnable recordingClock = new Runnable() {
        @Override public void run() {
            VoiceDraft draft = model.draft();
            if (draft == null || !draft.recording() || shown != Phase.RECORDING || !active()) return;
            drawDraft(draft);
            activity.main.postDelayed(this, 70);
        }
    };

    private void hideDialog() {
        activity.main.removeCallbacks(recordingClock);
        if (controls != null && playback.owns(controls)) playback.close();
        controls = null;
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

    private Call audio(MessageRow row) throws java.io.IOException {
        return group || (sharedMedia && row.fileId != null)
                ? activity.session.data.voiceContent(row.fileId)
                : activity.session.data.audio(path + "/messages/" + row.id + "/audio");
    }

    @Override public void bind(View root, MessageRow row) {
        MessageRow previous = (MessageRow) root.getTag();
        boolean changed = previous == null || previous.id != row.id
                || !java.util.Objects.equals(previous.fileId, row.fileId);
        if (changed) {
            unbind(root);
            root.<VoiceWaveform>findViewById(R.id.voiceWave).levels(null, false);
            TextView clock = root.findViewById(R.id.voiceClock);
            clock.setText(row.durationMs > 0 ? VoicePlayback.duration(row.durationMs) : "--:--");
            clock.setTag(clock.getText());
            transcript.bind(root, row.id);
        }
        root.setTag(row);
        root.findViewById(R.id.voicePlay).setOnClickListener(view -> {
            if (!active() || activity.calls.isActive() || model.draft() != null || playback.toggle(root)) return;
            try {
                playback.play(root, audio(row));
            } catch (Exception failure) {
                activity.loadError();
            }
        });
        root.findViewById(R.id.voiceTranscribe).setOnClickListener(view -> {
            if (!active() || activity.calls.isActive() || model.draft() != null) return;
            playback.close();
            transcript.toggle(root, row.id, () -> audio(row));
        });
    }

    @Override public void unbind(View root) {
        if (playback.owns(root)) playback.close();
        transcript.unbind(root);
        root.setTag(null);
        root.findViewById(R.id.voicePlay).setOnClickListener(null);
        root.findViewById(R.id.voiceTranscribe).setOnClickListener(null);
    }
}
