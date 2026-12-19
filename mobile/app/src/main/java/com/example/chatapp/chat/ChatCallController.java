package com.example.chatapp.chat;

import android.Manifest;
import android.content.pm.PackageManager;
import androidx.appcompat.app.AlertDialog;
import com.example.chatapp.R;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import okhttp3.Call;
import org.json.JSONObject;
import org.webrtc.PeerConnection.IceServer;

final class ChatCallController {
    private final ChatActivity activity;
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
    private long lifecycle;

    ChatCallController(ChatActivity activity) {
        this.activity = activity;
    }

    boolean isActive() {
        return starting || callId != 0;
    }

    private void runCall(ChatActivity.Work<JSONObject> operation, Consumer<JSONObject> success, Runnable error) {
        long owner = lifecycle;
        activity.runWhile(() -> owner == lifecycle && activity.foreground, operation, success, error);
    }

    void stop(boolean authenticated) {
        long id = callId;
        if (id != 0 && (peer != null || pendingIce != null) && authenticated && !ending) {
            activity.enqueue(() -> {
                try {
                    activity.session.data.post("/calls/" + id, ChatData.object("action", "END"));
                } catch (Exception ignored) {
                    // The server also expires a call after control disconnects.
                }
            });
        }
        close();
    }

    void changed(long id) {
        if (id <= 0 || !activity.foreground || (callId != 0 && callId != id)) {
            return;
        }
        runCall(() -> activity.session.data.get("/calls/" + id), this::onCall, () -> {});
    }

    void receive(JSONObject signal) {
        long id = signal.optLong("callId");
        if (!activity.foreground || ending || id <= 0 || id != callId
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
        runCall(() -> activity.session.data.getActiveCall(), active -> {
            if (active != null) {
                onCall(active);
            } else if (callId != 0) {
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
        runCall(() -> activity.session.data.get(path + "/calls" + ChatActivity.PAGE + ChatData.parameter("before", cursor)), page -> {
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
        if (isActive()) {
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
            activity.onCallAudioChanged(false);
            runCall(() -> activity.session.data.post(path + "/calls", ChatData.object("clientCallId", clientId)), call -> {
                starting = false;
                outgoingId = null;
                if (call == null || call.optLong("callId") <= 0 || call.optLong("callerId") != activity.session.user) {
                    activity.onCallAudioChanged(false);
                    callError();
                    return;
                }
                mediaConsentCall = call.optLong("callId");
                onCall(call);
                if (!isActive()) activity.onCallAudioChanged(false);
            }, () -> {
                starting = false;
                activity.onCallAudioChanged(false);
                callError();
            });
        });
    }

    private void onCall(JSONObject call) {
        if (!activity.foreground || call == null || call.optLong("callId") <= 0) {
            return;
        }
        long id = call.optLong("callId");
        String status = call.optString("status");
        boolean caller = call.optLong("callerId") == activity.session.user;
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
        callStatus = status;
        if (callDialog != null) {
            callDialog.dismiss();
        }
        activity.onCallAudioChanged(!"RINGING".equals(status));
        if ("RINGING".equals(status)) {
            var dialog = new AlertDialog.Builder(activity).setCancelable(false)
                    .setMessage(caller ? R.string.chat_call_outgoing : R.string.chat_call_incoming)
                    .setNegativeButton(caller ? android.R.string.cancel : R.string.chat_call_reject,
                            (view, button) -> updateCall(id, caller ? "CANCEL" : "REJECT"));
            if (!caller) {
                dialog.setPositiveButton(R.string.chat_call_accept, (view, button) ->
                        activity.withMicrophone(() -> updateCall(id, "ACCEPT")));
            }
            callDialog = dialog.show();
            return;
        }
        callDialog = new AlertDialog.Builder(activity).setCancelable(false)
                .setMessage("CONNECTED".equals(status) ? R.string.chat_call_connected : R.string.chat_call_connecting)
                .setNegativeButton(R.string.chat_call_end, (view, button) -> updateCall(id, "END")).show();
        if (peer == null && pendingIce == null && "ACCEPTED".equals(status)) {
            preparePeer(id, caller);
        }
    }

    private void preparePeer(long id, boolean caller) {
        if (!microphoneGranted()) {
            updateCall(id, "FAILED");
            return;
        }
        ChatActivity.Session owner = activity.session;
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
            CallIceServers.fetch(request, owner.user, servers -> activity.main.post(() -> {
                if (pendingIce != request) return;
                if (!owner.isActive() || !activity.foreground || activity.isFinishing() || activity.isDestroyed()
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
        return activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void cancelIce() {
        if (pendingIce != null) {
            pendingIce.cancel();
            pendingIce = null;
        }
    }

    private void openPeer(long id, boolean caller, List<IceServer> servers) {
        peer = new DirectVoicePeer(activity, activity.main, new DirectVoicePeer.Events() {
            @Override public void signal(String kind, String payload) {
                if (id == callId) {
                    try {
                        if (!activity.sendSignal(ChatData.object("callId", id, "kind", kind, "payload", payload))) {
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
        if (id != callId || ending || !activity.foreground) {
            return;
        }
        ending = "END".equals(action) || "FAILED".equals(action);
        if (ending) cancelIce();
        if (ending && peer != null) {
            peer.close();
            peer = null;
        }
        runCall(() -> activity.session.data.post("/calls/" + id, ChatData.object("action", action)), call -> {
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
        cancelIce();
        lifecycle++;
        starting = false;
        ending = false;
        outgoingId = null;
        callId = 0;
        mediaConsentCall = 0;
        callStatus = null;
        pendingSignals.clear();
        if (callDialog != null) {
            callDialog.dismiss();
            callDialog = null;
        }
        if (peer != null) {
            peer.close();
            peer = null;
        }
        activity.onCallAudioChanged(false);
    }

    private void callError() {
        android.widget.Toast.makeText(activity, R.string.chat_call_failed, android.widget.Toast.LENGTH_SHORT).show();
    }
}
