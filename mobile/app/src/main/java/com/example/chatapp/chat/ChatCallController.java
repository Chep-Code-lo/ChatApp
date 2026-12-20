package com.example.chatapp.chat;

import android.Manifest;
import android.app.Application;
import android.content.pm.PackageManager;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.widget.TextView;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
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
    private final java.util.ArrayDeque<String> unsent = new java.util.ArrayDeque<>();
    private final Runnable controlTimeout = this::controlExpired;
    private DirectVoicePeer peer;
    private Call pendingIce;
    private CallSheet callDialog;
    private long remoteUser, connectedSince;
    private long callId;
    private long mediaConsentCall;
    private String callStatus;
    private String outgoingId;
    private long outgoingCallee;
    private final Runnable deadline = this::checkDeadline;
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
        return session.isActive() && (session.detachedCall == this || screen() != null);
    }

    void attach() {
        if (session.detachedCall == this) session.detachedCall = null;
        main.removeCallbacks(abandoned);
        if (peer != null && !ending) keepAudioWhileBackgrounded();
        if (isActive()) render();
    }

    long incomingId() {
        return !caller && "RINGING".equals(callStatus) && !deciding ? callId : 0;
    }

    private void keepAudioWhileBackgrounded() {
        ChatActivity host = screen();
        if (host != null && microphoneGranted()) CallAudioService.begin(host, this);
    }

    boolean detachForBackground() {
        if (peer == null || ending || !CallAudioService.owns(this) || !microphoneGranted()) return false;
        dismiss();
        session.detachedCall = this;
        return true;
    }

    void backgroundUnavailable() {
        // A platform denial must never leave the microphone open without a visible owner.
        if (session.detachedCall == this && !main.hasCallbacks(abandoned)) stop(session.isActive());
    }

    void detachForRotation() {
        dismiss();
        session.detachedCall = this;
        main.postDelayed(abandoned, 10_000);
    }

    private final Runnable abandoned = () -> {
        if (session.detachedCall == this) {
            stop(session.isActive());
        }
    };

    @Override protected void onCleared() {
        if (session != null && isActive()) stop(session.isActive());
        // Keep any in-flight start/accept receipt so a late success can be cancelled.
        main.removeCallbacks(abandoned);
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
        ChatActivity host = screen();
        return starting || callId != 0 || (host != null && host.rooms != null && host.rooms.active());
    }

    private void runCall(ChatActivity.Work<JSONObject> operation, Consumer<JSONObject> success, Runnable error) {
        runCall(operation, success, error, false, null);
    }

    private void runCall(ChatActivity.Work<JSONObject> operation, Consumer<JSONObject> success, Runnable error,
                         boolean terminal, Consumer<JSONObject> afterExit) {
        long owner = lifecycle;
        ChatActivity.Session login = session;
        try {
            login.callWork.execute(login.guard.ifActive(() -> {
                // A queued reject, cancel or hangup must still reach the server on immediate exit.
                if (owner != lifecycle && !terminal) return;
                try {
                    JSONObject result = operation.run();
                    main.post(() -> {
                        if (owner == lifecycle && activeWindow()) success.accept(result);
                        else if (afterExit != null && login.isActive()) afterExit.accept(result);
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
        if (callId != 0 && authenticated && !ending && !deciding) {
            if (caller && "RINGING".equals(callStatus)) finishOnExit(session, callId, true);
            else if (peer != null || pendingIce != null) finishOnExit(session, callId, false);
        }
        close();
    }

    private static void finishOnExit(ChatActivity.Session login, long id, boolean ringing) {
        try {
            login.callWork.execute(login.guard.ifActive(() -> {
                try {
                    login.data.changeCall(id, ringing ? "cancel" : "end");
                } catch (Exception ignored) {
                    // The server also expires a call after control disconnects.
                }
            }));
        } catch (RejectedExecutionException loggedOut) {
            // The session no longer owns the call.
        }
    }

    void changed(long id) {
        changed(id, null);
    }

    void changed(long id, JSONObject callerInfo) {
        if (id <= 0 || !activeWindow() || (callId != 0 && callId != id)) {
            return;
        }
        runCall(() -> session.data.callDetail(id), detail -> onCall(detail, callerInfo), () -> {});
    }

    void receive(JSONObject signal) {
        long id = ChatData.id(signal, "callId");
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

    void controlLost() {
        if (callId != 0 && !ending && !main.hasCallbacks(controlTimeout)) {
            main.postDelayed(controlTimeout, 30_000);
        }
    }

    private void controlExpired() {
        if (callId == 0 || ending) return;
        close();
        callError();
    }

    private boolean sendOrQueue(String frame) {
        if (frame == null || !activeWindow()) return false;
        if (unsent.isEmpty() && !main.hasCallbacks(controlTimeout) && session.realtime.send(frame)) return true;
        if (unsent.size() >= CallSignalPolicy.MAX_PENDING) return false;
        unsent.addLast(frame);
        controlLost();
        return true;
    }

    void refresh() {
        long pending = callId;
        if (pending == 0 || ending) return;
        runCall(() -> session.data.callDetail(pending), detail -> {
            if (callId != pending || ending) return;
            onCall(detail);
            if (callId != pending || ending) return;
            if (!detail.optString("status").equals(callStatus)) return;
            if (peer != null && (mediaConsentCall != pending || (caller
                    ? ChatData.id(detail, "callerId") != session.user
                    : ChatData.id(detail, "calleeId") != session.user || !wonAcceptance(detail)))) return;
            main.removeCallbacks(controlTimeout);
            // Replay only locally unsent frames, after REST confirms this session is still selected.
            while (!unsent.isEmpty() && peer != null) {
                if (!session.realtime.send(unsent.peekFirst())) {
                    controlLost();
                    break;
                }
                unsent.removeFirst();
            }
        }, () -> {
            if (pending == callId && peer == null && callStatus == null) close();
        });
    }

    private void checkDeadline() {
        long pending = callId;
        String phase = callStatus;
        if (pending == 0 || phase == null || ending || deciding) return;
        // The server decides MISSED/FAILED. Never leave a stale prompt open without WS.
        runCall(() -> session.data.callDetail(pending), detail -> {
            if (pending != callId || !phase.equals(callStatus)) return;
            if (phase.equals(detail.optString("status"))) {
                if ("ACCEPTED".equals(phase)) reportMedia(pending, false);
                else close();
            } else onCall(detail);
        }, () -> {
            if (pending == callId && phase.equals(callStatus)) close();
        });
    }

    private void scheduleDeadline(JSONObject detail) {
        main.removeCallbacks(deadline);
        if ("CONNECTED".equals(callStatus)) return;
        long delay = 30_000;
        if ("RINGING".equals(callStatus)) {
            try {
                long remaining = Instant.parse(detail.optString("expiresAt")).toEpochMilli() - System.currentTimeMillis();
                if (remaining > 0) delay = Math.min(delay, remaining);
            } catch (java.time.format.DateTimeParseException ignored) {
                // An absent timestamp still gets the server's maximum ringing interval.
            }
        }
        main.postDelayed(deadline, delay + 500);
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
            var history = new MaterialAlertDialogBuilder(activity).setTitle(R.string.chat_call_history)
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

    static int switchCallStatus(String status) {
        switch (status) {
            case "MISSED": return R.string.chat_call_missed;
            case "REJECTED": return R.string.chat_call_rejected;
            case "CANCELLED": return R.string.chat_call_cancelled;
            case "FAILED": return R.string.chat_call_failed;
            case "ENDED": return R.string.chat_call_ended;
            default: return R.string.chat_call;
        }
    }

    void start(long callee) {
        ChatActivity activity = screen();
        if (activity == null || isActive() || session.detachedCall != null || callee <= 0 || callee == session.user) {
            return;
        }
        if (outgoingId == null || outgoingCallee != callee) {
            outgoingCallee = callee;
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
            ChatActivity.Session login = session;
            runCall(() -> login.data.startCall(callee, clientId), call -> {
                starting = false;
                outgoingId = null;
                if (ChatData.id(call, "callId") == 0 || ChatData.id(call, "callerId") != session.user) {
                    audioChanged(false);
                    callError();
                    return;
                }
                mediaConsentCall = ChatData.id(call, "callId");
                onCall(call);
                if (!isActive()) audioChanged(false);
            }, () -> {
                starting = false;
                audioChanged(false);
                callError();
            }, false, call -> {
                long id = ChatData.id(call, "callId");
                if (id == 0 || ChatData.id(call, "callerId") != login.user) return;
                String status = call.optString("status");
                if ("RINGING".equals(status)) finishOnExit(login, id, true);
                else if ("ACCEPTED".equals(status) || "CONNECTED".equals(status)) finishOnExit(login, id, false);
            });
        });
    }

    private void onCall(JSONObject call) {
        onCall(call, null);
    }

    private void onCall(JSONObject call, JSONObject callerInfo) {
        long id = ChatData.id(call, "callId");
        if (!activeWindow() || id == 0) return;
        String status = call.optString("status");
        if (!"RINGING".equals(status)) PushCoordinator.get(getApplication()).callHandled(session.source, id);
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
        if (screen() != null && screen().rooms != null && screen().rooms.active()) return;
        long origin = ChatData.id(call, "callerId");
        long destination = ChatData.id(call, "calleeId");
        boolean outgoing = origin == session.user;
        boolean incoming = destination == session.user;
        if (origin == 0 || destination == 0 || outgoing == incoming || (outgoing && mediaConsentCall != id)) return;
        if ("RINGING".equals(status) && !call.isNull("acceptedBySessionId")) return;
        if (incoming && "RINGING".equals(status) && !deciding) {
            String name = ChatData.id(callerInfo, "userId") == origin ? callerInfo.optString("displayName") : "";
            PushCoordinator.get(getApplication()).ringing(session.source, call, false,
                    name.isBlank() ? getApplication().getString(R.string.app_name) : name);
        }
        if (!"RINGING".equals(status) && (mediaConsentCall != id || (incoming && !wonAcceptance(call)))) {
            if (callId == id) {
                close();
            }
            return;
        }
        if (id == callId && status.equals(callStatus) && callDialog != null && callDialog.isShowing()) {
            return;
        }
        callId = id;
        caller = outgoing;
        remoteUser = outgoing ? destination : origin;
        if ("CONNECTED".equals(status) && connectedSince == 0) connectedSince = android.os.SystemClock.elapsedRealtime();
        boolean changed = !status.equals(callStatus);
        callStatus = status;
        if (changed) scheduleDeadline(call);
        render();
        if (peer == null && pendingIce == null && "ACCEPTED".equals(status)) {
            preparePeer(id, caller);
        }
    }

    private boolean wonAcceptance(JSONObject call) {
        ChatSocketAccess access = ChatSocketAccess.read(session.data.accessToken(), session.user);
        return access != null && access.session.toString().equals(call.optString("acceptedBySessionId"));
    }

    void notification(JSONObject detail, PushCoordinator.CallAction action) {
        long id = ChatData.id(detail, "callId");
        if (id == 0 || screen() == null || ending || deciding || starting || screen().rooms.active()) return;
        onCall(detail);
        if (incomingId() != id || callDialog == null) return;
        if (action == PushCoordinator.CallAction.ANSWER) answer(id);
        if (action == PushCoordinator.CallAction.DECLINE) {
            dismiss();
            updateCall(id, "REJECT");
        }
    }

    private void answer(long id) {
        ChatActivity activity = screen();
        if (activity == null || incomingId() != id) return;
        activity.withMicrophone(() -> {
            if (incomingId() != id || screen() != activity) return;
            dismiss();
            updateCall(id, "ACCEPT");
        });
    }

    private void render() {
        ChatActivity activity = screen();
        if (activity == null || ending || deciding) return;
        dismiss();
        long id = callId;
        audioChanged(id != 0 && !"RINGING".equals(callStatus));
        if (id == 0 || callStatus == null) return;
        boolean ringing = "RINGING".equals(callStatus);
        boolean incoming = ringing && !caller;
        CallSheet controls = new CallSheet(activity);
        callDialog = controls;
        long user = remoteUser;
        controls.identity(activity.getString(R.string.chat_call),0);
        activity.run(() -> activity.get("/users/" + user), person -> {
            if (controls == callDialog && person != null && person.optLong("userId") == user
                    && !person.optString("displayName").isBlank()) {
                controls.identity(person.optString("displayName"),person.optLong("avatarFileId"));
            }
        }, () -> {});
        controls.state(false, incoming, !ringing, incoming ? R.string.chat_call_incoming
                : ringing ? R.string.chat_call_outgoing : connectedSince > 0 ? 0 : R.string.chat_call_connecting,
                connectedSince, () -> answer(id), () -> {
                    if (id != callId || controls != callDialog) return;
                    dismiss();
                    updateCall(id, ringing ? caller ? "CANCEL" : "REJECT" : "END");
                });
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
            reportMedia(id, false);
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
                    reportMedia(id, false);
                    return;
                }
                openPeer(id, caller, servers);
            }));
        } catch (IOException | RuntimeException unavailable) {
            reportMedia(id, false);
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
                        if (!sendOrQueue(frame)) {
                            reportMedia(id, false);
                        }
                    } catch (Exception failure) {
                        reportMedia(id, false);
                    }
                }
            }

            @Override public void media(boolean connected) {
                if (id == callId) {
                    reportMedia(id, connected);
                }
            }
        }, servers);
        try {
            peer.open(caller);
            if (peer != null && !ending) keepAudioWhileBackgrounded();
            renderAudio();
            for (JSONObject signal : pendingSignals) {
                if (peer == null) {
                    break;
                }
                peer.receive(signal.optString("kind"), signal.optString("payload"));
            }
            pendingSignals.clear();
        } catch (RuntimeException failure) {
            reportMedia(id, false);
        }
    }

    private void reportMedia(long id, boolean connected) {
        if (id != callId || ending || !activeWindow()) return;
        if (connected && sendOrQueue(ChatCallEvents.mediaState(id, true))) return;
        if (session.realtime.send(ChatCallEvents.mediaState(id, false))) close();
        else updateCall(id, "END");
        callError();
    }

    private void updateCall(long id, String action) {
        if (id != callId || ending || !activeWindow()) {
            return;
        }
        boolean decision = "ACCEPT".equals(action) || "REJECT".equals(action) || "CANCEL".equals(action);
        if (decision && deciding) return;
        if (incomingId() == id) PushCoordinator.get(getApplication()).callHandled(session.source, id);
        if (decision) deciding = true;
        // Consent precedes the request. A lost response may be reconciled by REST only
        // when acceptedBySessionId proves this installation actually won.
        if ("ACCEPT".equals(action)) mediaConsentCall = id;
        ending = "END".equals(action);
        if (ending) cancelIce();
        if (ending && peer != null) {
            peer.close();
            peer = null;
            CallAudioService.finish(this);
        }
        ChatActivity.Session login = session;
        runCall(() -> login.data.changeCall(id, action.toLowerCase(java.util.Locale.ROOT)), call -> {
            if (decision) deciding = false;
            if (id != callId) {
                return;
            }
            if (ChatData.id(call, "callId") != id) {
                close();
                callError();
                return;
            }
            onCall(call);
        }, () -> {
            if (decision) deciding = false;
            if (id != callId) {
                return;
            }
            if (ending) close();
            else {
                callStatus = null;
                refresh();
            }
            callError();
        }, !"ACCEPT".equals(action), call -> {
            if (!"ACCEPT".equals(action) || ChatData.id(call, "callId") != id
                    || ChatData.id(call, "calleeId") != login.user) return;
            ChatSocketAccess access = ChatSocketAccess.read(login.data.accessToken(), login.user);
            if (access != null && access.session.toString().equals(call.optString("acceptedBySessionId"))
                    && "ACCEPTED".equals(call.optString("status"))) finishOnExit(login, id, false);
        });
    }

    void close() {
        CallAudioService.finish(this);
        if (session.detachedCall == this) {
            session.detachedCall = null;
            ChatActivity visible = session.visibleScreen();
            if (visible == null || !visible.usesChatEvents()) session.realtime.stop();
        }
        main.removeCallbacks(abandoned);
        main.removeCallbacks(deadline);
        main.removeCallbacks(controlTimeout);
        unsent.clear();
        cancelIce();
        lifecycle++;
        starting = false;
        ending = false;
        deciding = false;
        outgoingId = null;
        if (callId != 0 && screen() != null) screen().refreshCallHistory();
        remoteUser = connectedSince = 0;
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
