package com.example.chatapp.chat;

import android.Manifest;
import android.app.Application;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.AndroidViewModel;
import com.example.chatapp.R;
import com.example.chatapp.core.push.PushCoordinator;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import okhttp3.Call;
import org.json.JSONObject;
import org.webrtc.PeerConnection.IceServer;

public final class ChatCallController extends AndroidViewModel {
    private final Handler main = new Handler(Looper.getMainLooper());
    private ChatActivity.Session session;
    private final List<JSONObject> pendingSignals = new ArrayList<>();
    private DirectVoicePeer peer;
    private Call pendingIce;
    private AlertDialog callDialog;
    private long callId;
    private long mediaConsentCall;
    private String callStatus;
    private String outgoingId;
    private boolean starting;
    private boolean ending;
    private boolean caller;
    private boolean deciding;
    private volatile long lifecycle;

    public ChatCallController(Application application) {
        super(application);
    }

    void bind(ChatActivity.Session owner) {
        if (session != null && session != owner) close();
        session = owner;
    }

    private ChatActivity screen() {
        ChatActivity host = session.visibleScreen();
        return host != null && host.calls == this ? host : null;
    }

    private boolean activeWindow() {
        return session.isActive() && (session.rotatingCall == this || screen() != null);
    }

    void attach() {
        if (session.rotatingCall == this) session.rotatingCall = null;
        main.removeCallbacks(abandoned);
        if (isActive()) render();
    }

    void detachForRotation() {
        dismiss();
        session.rotatingCall = this;
        main.postDelayed(abandoned, 10_000);
    }

    private final Runnable abandoned = () -> {
        if (session.rotatingCall == this) {
            stop(session.isActive());
            if (session.visibleScreen() == null) session.realtime.stop();
        }
    };

    @Override protected void onCleared() {
        if (session != null && isActive()) stop(session.isActive());
        main.removeCallbacksAndMessages(null);
    }

    private void dismiss() {
        if (callDialog != null) {
            callDialog.dismiss();
            callDialog = null;
        }
    }

    private void audioChanged(boolean microphone) {
        ChatActivity host = screen();
        if (host != null) host.onCallAudioChanged(microphone);
    }

    boolean isActive() {
        return starting || callId != 0;
    }

    private void runCall(ChatActivity.Work<JSONObject> operation, Consumer<JSONObject> success, Runnable error) {
        long owner = lifecycle;
        // A confirmed hangup still has to reach the server if the host immediately exits.
        boolean terminal = ending;
        ChatActivity.Session login = session;
        try {
            login.callWork.execute(login.guard.ifActive(() -> {
                if (owner != lifecycle && !terminal) return;
                try {
                    JSONObject result = operation.run();
                    main.post(() -> {
                        if (owner == lifecycle && activeWindow()) success.accept(result);
                    });
                } catch (Exception failure) {
                    main.post(() -> {
                        if (owner == lifecycle && activeWindow()) error.run();
                    });
                }
            }));
        } catch (RejectedExecutionException loggedOut) {
            close();
        }
    }

    void stop(boolean authenticated) {
        long id = callId;
        if (id != 0 && (peer != null || pendingIce != null) && authenticated && !ending) {
            ChatActivity.Session login = session;
            try {
                login.callWork.execute(login.guard.ifActive(() -> {
                    try {
                        login.data.post("/calls/" + id, ChatData.object("action", "END"));
                    } catch (Exception ignored) {
                        // The server also expires a call after control disconnects.
                    }
                }));
            } catch (RejectedExecutionException loggedOut) {
                // Local resources still need to be released.
            }
        }
        close();
    }

    void changed(long id) {
        if (id <= 0 || !activeWindow() || (callId != 0 && callId != id)) {
            return;
        }
        runCall(() -> session.data.get("/calls/" + id), this::onCall, () -> {});
    }

    void receive(JSONObject signal) {
        long id = signal.optLong("callId");
        if (!activeWindow() || ending || id <= 0 || id != callId
                || !CallSignalPolicy.valid(signal.optString("kind"), signal.optString("payload"))) {
            return;
        }
        if (peer != null) {
            peer.receive(signal.optString("kind"), signal.optString("payload"));
        } else if (pendingSignals.size() < CallSignalPolicy.MAX_PENDING) {
            pendingSignals.add(signal);
        }
    }

    void refresh() {
        long pending = callId;
        runCall(session.data::getActiveCall, active -> {
            if (active != null) {
                onCall(active);
            } else if (pending != 0 && pending == callId) {
                close();
            }
        }, () -> {
            // If a decision and its reconciliation both failed, the dismissed ringing
            // prompt must not leave an invisible recording behind a stale call ID.
            if (pending != 0 && pending == callId && peer == null && callStatus == null
                    && (callDialog == null || !callDialog.isShowing())) close();
        });
    }

    void history(String path, String cursor) {
        runCall(() -> session.data.get(path + "/calls" + ChatActivity.PAGE + ChatData.parameter("before", cursor)), page -> {
            ChatActivity activity = screen();
            if (activity == null) return;
            List<JSONObject> calls = ChatActivity.items(page);
            String[] entries = new String[calls.size()];
            for (int index = 0; index < calls.size(); index++) {
                JSONObject call = calls.get(index);
                int state = switchCallStatus(call.optString("status"));
                String date = MessageDisplay.dateTime(call.optString("createdAt"), ZoneId.systemDefault());
                String duration = MessageDisplay.callDuration(call.opt("durationSeconds"),
                        !call.isNull("connectedAt"), !call.isNull("endedAt"));
                entries[index] = activity.getString(state) + (date.isBlank() ? "" : " · " + date)
                        + (duration.isEmpty() ? "" : " · " + duration);
            }
            var history = new AlertDialog.Builder(activity).setTitle(R.string.chat_call_history)
                    .setNegativeButton(android.R.string.cancel, null);
            if (entries.length == 0) {
                history.setMessage(R.string.chat_call_history_empty);
            } else {
                history.setItems(entries, null);
            }
            String next = ChatData.cursor(page);
            if (next != null && !next.equals(cursor)) {
                history.setPositiveButton(R.string.chat_loading_more, (dialog, button) -> history(path, next));
            }
            history.show();
        }, this::callError);
    }

    private static int switchCallStatus(String status) {
        switch (status) {
            case "MISSED": return R.string.chat_call_missed;
            case "REJECTED": return R.string.chat_call_rejected;
            case "CANCELLED": return R.string.chat_call_cancelled;
            case "FAILED": return R.string.chat_call_failed;
            case "ENDED": return R.string.chat_call_ended;
            default: return R.string.chat_call;
        }
    }

    void start(String path) {
        ChatActivity activity = screen();
        if (activity == null || isActive()) {
            return;
        }
        if (outgoingId == null) {
            outgoingId = java.util.UUID.randomUUID().toString();
        }
        String clientId = outgoingId;
        long owner = lifecycle;
        activity.withMicrophone(() -> {
            if (owner != lifecycle || isActive()) {
                return;
            }
            starting = true;
            audioChanged(false);
            runCall(() -> session.data.post(path + "/calls", ChatData.object("clientCallId", clientId)), call -> {
                starting = false;
                outgoingId = null;
                if (call == null || call.optLong("callId") <= 0 || call.optLong("callerId") != session.user) {
                    audioChanged(false);
                    callError();
                    return;
                }
                mediaConsentCall = call.optLong("callId");
                onCall(call);
                if (!isActive()) audioChanged(false);
            }, () -> {
                starting = false;
                audioChanged(false);
                callError();
            });
        });
    }

    private void onCall(JSONObject call) {
        if (!activeWindow() || call == null || call.optLong("callId") <= 0) {
            return;
        }
        long id = call.optLong("callId");
        String status = call.optString("status");
        if (callId != 0 && callId != id) {
            return;
        }
        if (!List.of("RINGING", "ACCEPTED", "CONNECTED").contains(status)) {
            if (callId == id) {
                close();
                if ("FAILED".equals(status) || "MISSED".equals(status)) {
                    callError();
                }
            }
            return;
        }
        if (ending || ("RINGING".equals(status) && (peer != null || pendingIce != null))) {
            return;
        }
        if (!"RINGING".equals(status) && mediaConsentCall != id) {
            if (callId == id) {
                close();
            }
            return;
        }
        if (id == callId && status.equals(callStatus) && callDialog != null && callDialog.isShowing()) {
            return;
        }
        callId = id;
        caller = call.optLong("callerId") == session.user;
        callStatus = status;
        render();
        if (peer == null && pendingIce == null && "ACCEPTED".equals(status)) {
            preparePeer(id, caller);
        }
    }

    private void render() {
        ChatActivity activity = screen();
        if (activity == null || ending || deciding) return;
        dismiss();
        long id = callId;
        audioChanged(id != 0 && !"RINGING".equals(callStatus));
        if (id == 0 || callStatus == null) return;
        if ("RINGING".equals(callStatus)) {
            var dialog = new AlertDialog.Builder(activity).setCancelable(false)
                    .setMessage(caller ? R.string.chat_call_outgoing : R.string.chat_call_incoming)
                    .setNegativeButton(caller ? android.R.string.cancel : R.string.chat_call_reject,
                            (view, button) -> updateCall(id, caller ? "CANCEL" : "REJECT"));
            if (!caller) {
                dialog.setPositiveButton(R.string.chat_call_accept, null);
            }
            callDialog = dialog.show();
            if (!caller) {
                PushCoordinator.get(activity).callHandled(session.source, id);
                // Keep the prompt available if Android denies microphone access.
                callDialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(button ->
                        activity.withMicrophone(() -> {
                            if (id != callId || !"RINGING".equals(callStatus)) return;
                            dismiss();
                            updateCall(id, "ACCEPT");
                        }));
            }
            return;
        }
        View controls = activity.getLayoutInflater().inflate(R.layout.media_call_controls, null);
        callDialog = new AlertDialog.Builder(activity).setCancelable(false)
                .setMessage("CONNECTED".equals(callStatus) ? R.string.chat_call_connected : R.string.chat_call_connecting)
                .setView(controls)
                .setNegativeButton(R.string.chat_call_end, (view, button) -> updateCall(id, "END")).show();
        controls.findViewById(R.id.mediaCallMicButton).setOnClickListener(view -> {
            if (id != callId || peer == null) return;
            if (!peer.toggleMicrophone()) audioError();
            renderAudio();
        });
        controls.findViewById(R.id.mediaCallSpeakerButton).setOnClickListener(view -> {
            if (id != callId || peer == null) return;
            if (!peer.toggleSpeaker()) audioError();
            renderAudio();
        });
        renderAudio();
    }

    private void renderAudio() {
        if (callDialog == null || !callDialog.isShowing()) return;
        View mic = callDialog.findViewById(R.id.mediaCallMicButton);
        if (mic == null) return;
        View speaker = callDialog.findViewById(R.id.mediaCallSpeakerButton);
        mic.setEnabled(peer != null);
        speaker.setEnabled(peer != null && peer.canSwitchSpeaker());
        boolean muted = peer != null && !peer.microphoneEnabled();
        boolean loud = peer != null && peer.speakerEnabled();
        mic.setSelected(muted);
        speaker.setSelected(loud);
        label(mic, R.id.mediaCallMicLabel, peer == null ? R.string.media_mic
                : muted ? R.string.media_mic_off : R.string.media_mic_on);
        label(speaker, R.id.mediaCallSpeakerLabel, peer == null ? R.string.media_speaker
                : loud ? R.string.media_speaker_on : peer.earpieceEnabled()
                ? R.string.media_speaker_off : R.string.media_call_other_audio);
    }

    private void label(View button, int labelId, int text) {
        TextView label = callDialog.findViewById(labelId);
        label.setText(text);
        button.setContentDescription(label.getText());
    }

    private void audioError() {
        if (screen() != null) {
            android.widget.Toast.makeText(getApplication(), R.string.media_call_audio_error, android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private void preparePeer(long id, boolean caller) {
        if (!microphoneGranted()) {
            updateCall(id, "FAILED");
            return;
        }
        ChatActivity.Session owner = session;
        // The optional ChatActivity.open overload can supply a still-valid configuration.
        // The normal login path passes an empty list, so each new call gets its own lease.
        if (CallIceServers.usable(owner.iceServers, owner.user, Instant.now().getEpochSecond())) {
            openPeer(id, caller, owner.iceServers);
            return;
        }
        try {
            Call request = owner.data.iceServers();
            pendingIce = request;
            // Keep the serial REST queue free for hangup and remote call-state changes.
            CallIceServers.fetch(request, owner.user, servers -> main.post(() -> {
                if (pendingIce != request) return;
                if (!owner.isActive() || !activeWindow()
                        || ending || id != callId || mediaConsentCall != id || peer != null) return;
                pendingIce = null;
                if (!microphoneGranted() || !CallIceServers.usable(servers, owner.user, Instant.now().getEpochSecond())) {
                    updateCall(id, "FAILED");
                    return;
                }
                openPeer(id, caller, servers);
            }));
        } catch (IOException | RuntimeException unavailable) {
            updateCall(id, "FAILED");
        }
    }

    private boolean microphoneGranted() {
        return getApplication().checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void cancelIce() {
        if (pendingIce != null) {
            pendingIce.cancel();
            pendingIce = null;
        }
    }

    private void openPeer(long id, boolean caller, List<IceServer> servers) {
        peer = new DirectVoicePeer(getApplication(), main, new DirectVoicePeer.Events() {
            @Override public void audioChanged() {
                if (id == callId) renderAudio();
            }

            @Override public void signal(String kind, String payload) {
                if (id == callId) {
                    try {
                        String frame = ChatCallEvents.encode(ChatData.object("callId", id, "kind", kind, "payload", payload));
                        if (!activeWindow() || !session.realtime.send(frame)) {
                            updateCall(id, "FAILED");
                        }
                    } catch (Exception failure) {
                        updateCall(id, "FAILED");
                    }
                }
            }

            @Override public void media(boolean connected) {
                if (id == callId) {
                    updateCall(id, connected ? "CONNECTED" : "FAILED");
                }
            }
        }, servers);
        try {
            peer.open(caller);
            renderAudio();
            for (JSONObject signal : pendingSignals) {
                if (peer == null) {
                    break;
                }
                peer.receive(signal.optString("kind"), signal.optString("payload"));
            }
            pendingSignals.clear();
        } catch (RuntimeException failure) {
            updateCall(id, "FAILED");
        }
    }

    private void updateCall(long id, String action) {
        if (id != callId || ending || !activeWindow()) {
            return;
        }
        boolean decision = "ACCEPT".equals(action) || "REJECT".equals(action) || "CANCEL".equals(action);
        if (decision && deciding) return;
        if (decision) deciding = true;
        ending = "END".equals(action) || "FAILED".equals(action);
        if (ending) cancelIce();
        if (ending && peer != null) {
            peer.close();
            peer = null;
        }
        ChatActivity.Session login = session;
        runCall(() -> login.data.post("/calls/" + id, ChatData.object("action", action)), call -> {
            if (decision) deciding = false;
            if (id != callId) {
                return;
            }
            if (call == null || call.optLong("callId") != id) {
                close();
                callError();
                return;
            }
            if ("ACCEPT".equals(action) && "ACCEPTED".equals(call.optString("status"))) {
                mediaConsentCall = id;
            }
            onCall(call);
        }, () -> {
            if (decision) deciding = false;
            if (id != callId) {
                return;
            }
            if (ending) {
                close();
            }
            callStatus = null;
            refresh();
            callError();
        });
    }

    void close() {
        if (session.rotatingCall == this) session.rotatingCall = null;
        main.removeCallbacks(abandoned);
        cancelIce();
        lifecycle++;
        starting = false;
        ending = false;
        deciding = false;
        outgoingId = null;
        callId = 0;
        mediaConsentCall = 0;
        callStatus = null;
        pendingSignals.clear();
        dismiss();
        if (peer != null) {
            peer.close();
            peer = null;
        }
        audioChanged(false);
    }

    private void callError() {
        if (screen() != null) android.widget.Toast.makeText(getApplication(), R.string.chat_call_failed, android.widget.Toast.LENGTH_SHORT).show();
    }
}
