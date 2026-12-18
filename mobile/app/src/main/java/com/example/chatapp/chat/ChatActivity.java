package com.example.chatapp.chat;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import com.example.chatapp.R;
import com.example.chatapp.auth.ProfileActivity;
import com.example.chatapp.group.GroupListActivity;
import java.lang.ref.WeakReference;
import java.net.URI;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.PeerConnection;

public abstract class ChatActivity extends AppCompatActivity {
    private static final String STATE_ACCOUNT = "chat.accountId";
    private static volatile Session currentSession;
    private static WeakReference<ChatActivity> displayed = new WeakReference<>(null);
    static final String PAGE = "?limit=30";

    static final class Session {
        final Object identity = new Object();
        final long user;
        final ChatSessionGuard guard;
        final ChatData data;
        final List<PeerConnection.IceServer> iceServers;
        final ChatOutbox outbox = new ChatOutbox();

        Session(long user, URI backend, Supplier<String> accessToken, List<PeerConnection.IceServer> iceServers) {
            this.user = user;
            this.guard = new ChatSessionGuard(() -> currentSession == this, accessToken);
            this.data = new ChatData(backend, guard);
            this.iceServers = List.copyOf(iceServers);
        }
    }

    public static void open(Context context, URI backend, long accountId, Supplier<String> accessToken) {
        open(context, backend, accountId, accessToken, List.of());
    }

    public static void open(Context context, URI backend, long accountId, Supplier<String> accessToken,
                            List<PeerConnection.IceServer> iceServers) {
        clearSession();
        currentSession = new Session(accountId, backend, accessToken, iceServers);
        context.startActivity(new Intent(context, ChatListActivity.class));
    }

    public static void clearSession() {
        Session previous = currentSession;
        currentSession = null;
        ChatActivity activity = displayed.get();
        if (activity != null && previous != null && activity.session == previous) {
            activity.runOnUiThread(() -> {
                activity.microphoneAction = null;
                activity.network.shutdownNow();
                activity.calls.close();
                activity.realtime.stop();
                activity.finish();
            });
        }
    }

    final Handler main = new Handler(Looper.getMainLooper());

    private final ExecutorService network = Executors.newSingleThreadExecutor();
    Session session;
    ChatCallController calls;
    private ChatRealtimeConnection realtime;
    private final LinkedHashSet<String> recentEventIds = new LinkedHashSet<>();
    boolean foreground;
    long generation;

    private Runnable microphoneAction;
    private final ActivityResultLauncher<String> microphone = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), allowed -> {
                Runnable action = microphoneAction;
                microphoneAction = null;
                if (session == null || session != currentSession || !foreground) {
                    return;
                }
                if (allowed && action != null) {
                    action.run();
                } else if (!allowed) {
                    android.widget.Toast.makeText(this, R.string.chat_voice_permission, android.widget.Toast.LENGTH_SHORT).show();
                }
            });

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        session = currentSession;
        if (session == null || (state != null && state.getLong(STATE_ACCOUNT, -1) != session.user)) {
            finish();
            return;
        }
        calls = new ChatCallController(this);
        realtime = new ChatRealtimeConnection(main, session.data, () -> currentSession == session,
                this::reconcile, this::socketEvent);
        showInitialScreen(state);
        bindTab(R.id.navChat, ChatListActivity.class);
        bindTab(R.id.navGroups, GroupListActivity.class);
        bindTab(R.id.navProfile, ProfileActivity.class);
        View media = findViewById(R.id.navMedia);
        if (media != null) media.setEnabled(false);
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle state) {
        if (session != null) state.putLong(STATE_ACCOUNT, session.user);
        super.onSaveInstanceState(state);
    }

    private void bindTab(int id, Class<? extends ChatActivity> target) {
        View tab = findViewById(id);
        if (tab == null) return;
        tab.setSelected(getClass() == target);
        tab.setOnClickListener(view -> {
            if (getClass() != target && session == currentSession) {
                startActivity(new Intent(this, target)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP));
            }
        });
    }

    protected final long accountId() {
        return session.user;
    }

    // Retained work must never hold the Activity or switch to a later login.
    protected final Object sessionIdentity() {
        return session == currentSession ? session.identity : null;
    }

    protected final java.util.concurrent.Callable<JSONObject> retainedPost(String path, JSONObject body) {
        Session owner = session;
        return () -> {
            if (owner != currentSession) throw new InterruptedException();
            JSONObject response = owner.data.postShared(path, body);
            if (owner != currentSession) throw new InterruptedException();
            return response;
        };
    }

    protected final JSONObject get(String path) throws Exception {
        return session.data.getShared(path);
    }

    protected final JSONObject post(String path, JSONObject body) throws Exception {
        return session.data.postShared(path, body);
    }

    protected final JSONObject patchShared(String path, JSONObject body) throws Exception {
        return session.data.patchShared(path, body);
    }

    protected final byte[] imageThumbnail(long fileId) throws java.io.IOException {
        return session.data.imageThumbnail(fileId);
    }

    protected final void deleteNoContent(String path) throws Exception {
        if (session.data.delete(path) != null) throw new java.io.IOException("Expected HTTP 204");
    }

    protected static int httpStatus(Exception failure) {
        return failure instanceof ChatData.ApiError ? ((ChatData.ApiError) failure).status : 0;
    }

    protected static String apiErrorCode(Exception failure) {
        return failure instanceof ChatData.ApiError ? ((ChatData.ApiError) failure).code : "";
    }

    protected static int retryAfterSeconds(Exception failure) {
        if (!(failure instanceof ChatData.ApiError)) return 0;
        try {
            return Math.max(0, Integer.parseInt(((ChatData.ApiError) failure).retryAfter));
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    protected boolean usesDirectEvents() {
        return true;
    }

    protected abstract void showInitialScreen(Bundle state);

    @Override
    protected void onStart() {
        super.onStart();
        if (isFinishing() || session == null || currentSession != session) {
            finish();
            return;
        }
        displayed = new WeakReference<>(this);
        foreground = true;
        if (usesDirectEvents()) {
            realtime.start();
        } else {
            refresh();
        }
    }

    @Override
    protected void onStop() {
        foreground = false;
        if (calls != null) {
            calls.stop(currentSession == session);
        }
        if (realtime != null) {
            realtime.stop();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (displayed.get() == this) {
            displayed.clear();
        }
        main.removeCallbacksAndMessages(null);
        network.shutdownNow();
        super.onDestroy();
    }

    private void reconcile() {
        refresh();
        calls.refresh();
    }

    final boolean sendSignal(JSONObject signal) {
        return realtime.send(signal.toString());
    }

    protected abstract void refresh();

    protected abstract void onConversationChanged(long conversationId);

    protected void prepareForCallAudio() {}

    private void socketEvent(String text) {
        try {
            JSONObject envelope = new JSONObject(text);
            JSONObject data = envelope.getJSONObject("data");
            String eventId = envelope.isNull("eventId") ? "" : envelope.optString("eventId");
            if (!eventId.isBlank()) {
                if (!recentEventIds.add(eventId)) {
                    return;
                }
                if (recentEventIds.size() > 256) {
                    recentEventIds.remove(recentEventIds.iterator().next());
                }
            }
            switch (envelope.optString("type")) {
                case "DIRECT_CHAT_CHANGED":
                case "message.created":
                case "message.reaction.updated":
                case "conversation.updated":
                case "conversation.read":
                    long id = data.optLong("conversationId");
                    if (id > 0) {
                        onConversationChanged(id);
                    } else {
                        refresh();
                    }
                    break;
                case "DIRECT_CALL_CHANGED":
                    calls.changed(data.getLong("callId"));
                    break;
                case "DIRECT_CALL_SIGNAL":
                    calls.receive(data);
                    break;
                default:
                    break;
            }
        } catch (org.json.JSONException ignored) {
            // Periodic reconciliation also recovers missed notifications.
        }
    }

    final void withMicrophone(Runnable action) {
        if (session == null || session != currentSession || !foreground || microphoneAction != null) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            action.run();
        } else {
            microphoneAction = action;
            microphone.launch(Manifest.permission.RECORD_AUDIO);
        }
    }

    final void loadError() {
        android.widget.Toast.makeText(this, R.string.chat_load_failed, android.widget.Toast.LENGTH_SHORT).show();
    }

    protected interface Work<T> {
        T run() throws Exception;
    }

    final void enqueue(Runnable task) {
        Session owner = session;
        if (owner != null && owner == currentSession && !network.isShutdown()) {
            network.execute(owner.guard.ifActive(task));
        }
    }

    protected final <T> void run(Work<T> operation, Consumer<T> completed, Runnable error) {
        long request = generation;
        runWhile(() -> request == generation, operation, completed, error);
    }

    protected final <T> void runWithError(Work<T> operation, Consumer<T> completed, Consumer<Exception> error) {
        long request = generation;
        runWhile(() -> request == generation, operation, completed, error);
    }

    final <T> void runWhile(BooleanSupplier relevant, Work<T> operation, Consumer<T> completed, Runnable error) {
        runWhile(relevant, operation, completed, failure -> error.run());
    }

    final <T> void runWhile(BooleanSupplier relevant, Work<T> operation, Consumer<T> completed,
                            Consumer<Exception> error) {
        enqueue(() -> {
            Runnable callback;
            try {
                T result = operation.run();
                callback = () -> completed.accept(result);
            } catch (Exception failure) {
                callback = () -> error.accept(failure);
            }
            Runnable deliver = callback;
            main.post(() -> {
                if (currentSession == session && !isFinishing() && !isDestroyed() && relevant.getAsBoolean()) {
                    deliver.run();
                }
            });
        });
    }

    static List<JSONObject> items(JSONObject page) {
        JSONArray array = page.optJSONArray("items");
        List<JSONObject> results = new ArrayList<>();
        if (array != null) {
            for (int index = 0; index < array.length(); index++) {
                JSONObject item = array.optJSONObject(index);
                if (item != null) {
                    results.add(item);
                }
            }
        }
        return results;
    }

    protected final String messagePreview(JSONObject message) {
        return MessageAdapter.describe(this, message, true);
    }

    static String time(String timestamp) {
        return MessageDisplay.time(timestamp, ZoneId.systemDefault());
    }
}
