package com.example.chatapp.chat;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.provider.Settings;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.lifecycle.ViewModelProvider;
import com.example.chatapp.R;
import com.example.chatapp.auth.ProfileActivity;
import com.example.chatapp.core.navigation.NexaNavigationBar;
import com.example.chatapp.core.push.PushCoordinator;
import com.example.chatapp.group.GroupDetailActivity;
import com.example.chatapp.group.GroupListActivity;
import com.example.chatapp.media.MediaFileSource;
import java.lang.ref.WeakReference;
import java.net.URI;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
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
    private static Consumer<Supplier<String>> refreshRequester;
    static final String PAGE = "?limit=30";

    static final class Session {
        final Object identity = new Object();
        final long user;
        final Supplier<String> source;
        final ChatSessionGuard guard;
        final ChatRealtimeConnection realtime;
        final ChatData data;
        final MediaFileSource files;
        final List<PeerConnection.IceServer> iceServers;
        final ChatOutbox outbox = new ChatOutbox();
        // Call requests and signaling must outlive the window during a configuration change.
        final ExecutorService callWork = Executors.newSingleThreadExecutor();
        // The same controller owns the peer and WS during rotation or an ongoing background call.
        ChatCallController detachedCall;
        // A screen rotation must not cancel a queued send or retain the old Activity.
        private final Handler delivery = new Handler(Looper.getMainLooper());
        private final ExecutorService sends = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
                new ArrayBlockingQueue<>(32));

        Session(long user, URI backend, Supplier<String> accessToken, List<PeerConnection.IceServer> iceServers,
                okhttp3.Call.Factory jsonCalls, okhttp3.WebSocket.Factory sockets) {
            this.user = user;
            this.source = accessToken;
            this.guard = new ChatSessionGuard(() -> currentSession == this, accessToken);
            this.data = jsonCalls == null ? new ChatData(backend, guard)
                    : sockets == null ? new ChatData(backend, guard, jsonCalls)
                    : new ChatData(backend, guard, jsonCalls, sockets);
            this.files = data.mediaFiles(user, this::isActive);
            this.iceServers = List.copyOf(iceServers);
            this.realtime = new ChatRealtimeConnection(new ChatRealtimeConnection.Scheduler() {
                @Override public void post(Runnable task, long delay) {
                    delivery.postDelayed(task, delay);
                }

                @Override public void remove(Runnable task) {
                    delivery.removeCallbacks(task);
                }
            }, data, user, () -> {
                if (currentSession == this && refreshRequester != null) refreshRequester.accept(source);
            }, this::connected, this::disconnected, this::event);
        }

        boolean isActive() {
            return currentSession == this;
        }

        ChatActivity visibleScreen() {
            ChatActivity screen = displayed.get();
            return currentSession == this && screen != null && screen.session == this && screen.foreground
                    && !screen.isFinishing() && !screen.isDestroyed() ? screen : null;
        }

        private void disconnected() {
            ChatActivity screen = visibleScreen();
            if (detachedCall != null) detachedCall.controlLost();
            else if (screen != null && screen.usesChatEvents()) screen.calls.controlLost();
        }

        private void connected() {
            if (detachedCall != null) detachedCall.refresh();
            ChatActivity screen = visibleScreen();
            if (screen == null || !screen.usesChatEvents()) return;
            screen.onChatConnected();
            screen.rooms.refresh();
            if (detachedCall == null) screen.calls.refresh();
        }

        private void event(String type, JSONObject payload, String eventId) {
            if (currentSession != this) return;
            ChatActivity screen = visibleScreen();
            if (detachedCall != null && type.startsWith("call.")) {
                ChatCallEvents.dispatch(detachedCall, type, payload);
                return;
            }
            if (screen != null) PushCoordinator.get(screen).realtime(source, type, payload, eventId);
            if ("message.created".equals(type) && confirmMessage(payload)) return;
            if (screen == null || !screen.usesChatEvents()) return;
            if (type.startsWith("room.")) {
                screen.rooms.event(type, payload);
            } else if (type.startsWith("call.")) {
                if ("call.ended".equals(type) || "call.cancelled".equals(type) || "call.rejected".equals(type)) {
                    screen.refreshCallHistory();
                }
                // Incoming one-to-one calls belong to the account, including in a group thread.
                ChatCallEvents.dispatch(screen.calls, type, payload);
            } else {
                screen.onChatEvent(type, payload);
            }
        }

        void sendMessage(ChatOutbox.Draft draft) {
            if (currentSession != this) return;
            try {
                sends.execute(() -> {
                    if (currentSession != this || outbox.find(draft.id) != draft) return;
                    try {
                        Long replyId = draft.reply == null ? null : draft.reply.messageId;
                        JSONObject saved = draft.attachment == null
                                ? data.sendTextMessage(draft.conversation, draft.id, draft.text, replyId)
                                : data.sendAttachmentMessage(draft.conversation, draft.id, draft.attachment);
                        if (!ChatTextReceipt.matches(saved, draft.conversation, user, draft)) {
                            throw new IllegalStateException("Mismatched message receipt");
                        }
                        delivery.post(() -> confirmMessage(saved));
                    } catch (Exception error) {
                        ChatOutbox.Failure reason = ChatTextReceipt.failure(error, draft, data);
                        delivery.post(() -> failMessage(draft, reason));
                    }
                });
            } catch (RejectedExecutionException busy) {
                failMessage(draft, ChatOutbox.Failure.RETRYABLE);
            }
        }

        boolean confirmMessage(JSONObject message) {
            long id = ChatData.id(message, "conversationId");
            if (currentSession != this || !ChatTextReceipt.accept(outbox, message, id, user)) return false;
            notifyMessage(id, message, null);
            return true;
        }

        private void failMessage(ChatOutbox.Draft draft, ChatOutbox.Failure reason) {
            if (currentSession == this && outbox.fail(draft, reason)) {
                notifyMessage(draft.conversation, null, reason);
            }
        }

        private void notifyMessage(long id, JSONObject saved, ChatOutbox.Failure failure) {
            ChatActivity screen = visibleScreen();
            if (screen != null) screen.onMessageResult(id, saved, failure);
        }
    }

    public static void open(Context context, URI backend, long accountId, Supplier<String> accessToken) {
        open(context, backend, accountId, accessToken, List.of());
    }

    public static void open(Context context, URI backend, long accountId, Supplier<String> accessToken,
                            List<PeerConnection.IceServer> iceServers) {
        open(context, backend, accountId, accessToken, iceServers, null);
    }

    static void open(Context context, URI backend, long accountId, Supplier<String> accessToken,
                     List<PeerConnection.IceServer> iceServers, okhttp3.Call.Factory jsonCalls) {
        open(context, backend, accountId, accessToken, iceServers, jsonCalls, null);
    }

    static void open(Context context, URI backend, long accountId, Supplier<String> accessToken,
                     List<PeerConnection.IceServer> iceServers, okhttp3.Call.Factory jsonCalls,
                     okhttp3.WebSocket.Factory sockets) {
        clearSession();
        currentSession = new Session(accountId, backend, accessToken, iceServers, jsonCalls, sockets);
        context.startActivity(new Intent(context, ChatListActivity.class));
    }

    /**
     * Auth may install its app-scoped, nonblocking refresh trigger on the main thread.
     * The argument is the exact login handle passed to open(). Auth coalesces REST requests.
     */
    public static void setRefreshRequester(Consumer<Supplier<String>> requester) {
        refreshRequester = requester;
    }

    private static ChatActivity visibleChat(Supplier<String> source) {
        Session owner = currentSession;
        if (owner == null || owner.source != source) return null;
        ChatActivity screen = owner.visibleScreen();
        return screen != null && screen.usesChatEvents() ? screen : null;
    }

    /** A socket subscription alone does not mean the user is looking at this message. */
    public static boolean displaysMessage(Supplier<String> source, JSONObject message) {
        ChatActivity screen = visibleChat(source);
        return screen != null && screen.showsConversation(ChatData.id(message, "conversationId"))
                && ChatData.isTimelineMessage(message);
    }

    boolean showsConversation(long conversationId) {
        return false;
    }

    public static boolean viewingConversation(Supplier<String> source, long conversationId) {
        ChatActivity screen = visibleChat(source);
        return screen != null && screen.showsConversation(conversationId);
    }

    public static void onVerifiedRoom(Supplier<String> source, long roomId) {
        ChatActivity screen = visibleChat(source);
        if (screen != null) screen.rooms.incoming(roomId);
    }

    /** The return value controls whether a message notification can be suppressed. */
    public static boolean onVerifiedPush(Supplier<String> source, long callId, long conversationId) {
        ChatActivity screen = visibleChat(source);
        if (screen == null) return false;
        if (callId > 0) {
            Session owner = screen.session;
            if (owner.detachedCall != null) owner.detachedCall.changed(callId);
            else screen.calls.changed(callId);
            return true;
        }
        if (conversationId <= 0) return false;
        // Lists still need the account's REST unread counts. A list refresh doesn't read a room.
        if (screen instanceof ChatDirectoryActivity || screen instanceof ChatConversationActivity) {
            screen.onConversationChanged(conversationId);
        }
        return screen.showsConversation(conversationId);
    }

    /** Call after updating this login's in-memory supplier, never with the refresh token. */
    public static void onAccessTokenRefreshed(Supplier<String> source) {
        Session owner = currentSession;
        if (owner != null && owner.source == source) {
            owner.delivery.post(owner.guard.ifActive(owner.realtime::tokenChanged));
        }
    }

    public static void clearSession() {
        Session previous = currentSession;
        currentSession = null;
        if (previous != null) {
            previous.sends.shutdownNow();
            previous.callWork.shutdownNow();
            previous.delivery.removeCallbacksAndMessages(null);
            Runnable stop = () -> {
                if (previous.detachedCall != null) previous.detachedCall.close();
                previous.realtime.stop();
            };
            if (Looper.myLooper() == previous.delivery.getLooper()) stop.run();
            else previous.delivery.post(stop);
        }
        ChatActivity activity = displayed.get();
        if (activity != null && previous != null && activity.session == previous) {
            activity.runOnUiThread(() -> {
                activity.microphoneAction = null;
                activity.network.shutdownNow();
                activity.rooms.stop(false);
                activity.calls.close();
                activity.finish();
            });
        }
    }

    final Handler main = new Handler(Looper.getMainLooper());

    private final ExecutorService network = Executors.newSingleThreadExecutor();
    Session session;
    ChatCallController calls;
    RoomController rooms;
    private Runnable videoAction;
    private final ActivityResultLauncher<String[]> videoPermissions = registerForActivityResult(
            new ActivityResultContracts.RequestMultiplePermissions(), granted -> {
                Runnable action = videoAction;
                videoAction = null;
                if (!canPrompt() || action == null) return;
                if (hasVideoPermissions()) action.run();
                else explainVideo();
            });

    private final ActivityResultLauncher<Intent> videoSettings = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                if (canPrompt() && !hasVideoPermissions()) explainVideo();
            });

    private void explainVideo() {
        boolean camera = checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
        boolean mic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        int message = camera ? R.string.chat_voice_permission : mic ? R.string.rtc_camera_only : R.string.rtc_permission;
        if (microphoneDialog != null) return;
        microphoneDialog = new AlertDialog.Builder(this).setMessage(message)
                .setNegativeButton(R.string.media_cancel, null)
                .setPositiveButton(R.string.media_open_settings, (dialog, which) -> {
                    try {
                        videoSettings.launch(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", getPackageName(), null)));
                    } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                        android.widget.Toast.makeText(this, message, android.widget.Toast.LENGTH_LONG).show();
                    }
                })
                .setOnDismissListener(dialog -> microphoneDialog = null).show();
    }

    private boolean hasVideoPermissions() {
        return checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
                && checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    void withMedia(boolean video, Runnable action) {
        if (!canPrompt() || videoAction != null || session.detachedCall != null) return;
        if (!video) withMicrophone(action);
        else if (hasVideoPermissions()) action.run();
        else {
            videoAction = action;
            videoPermissions.launch(new String[]{Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA});
        }
    }

    void refreshCallHistory() {}
    boolean foreground;
    long generation;

    private Runnable microphoneAction;
    private AlertDialog microphoneDialog;
    private long settingsCall;
    private final ActivityResultLauncher<Intent> microphoneSettings = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                long pending = settingsCall;
                settingsCall = 0;
                if (!canPrompt()) return;
                // Re-check the actual grant. Never auto-record or accept on return from Settings.
                if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                    android.widget.Toast.makeText(this, R.string.chat_voice_permission,
                            android.widget.Toast.LENGTH_SHORT).show();
                }
                if (pending != 0 && !calls.isActive()) calls.changed(pending);
            });
    private final ActivityResultLauncher<String> microphone = registerForActivityResult(
            new ActivityResultContracts.RequestPermission(), allowed -> {
                Runnable action = microphoneAction;
                microphoneAction = null;
                if (!canPrompt() || action == null) return;
                if (allowed) {
                    action.run();
                } else {
                    explainMicrophone(shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO));
                }
            });

    private boolean canPrompt() {
        return session != null && session == currentSession && foreground && !isFinishing() && !isDestroyed();
    }

    void explainMicrophone(boolean canAskAgain) {
        if (!canPrompt() || microphoneDialog != null) return;
        AlertDialog.Builder prompt = new AlertDialog.Builder(this)
                .setTitle(R.string.media_record_permission_title)
                .setMessage(R.string.chat_voice_permission)
                .setNegativeButton(R.string.media_cancel, null)
                .setOnDismissListener(dialog -> {
                    if (microphoneDialog == dialog) microphoneDialog = null;
                });
        if (!canAskAgain) {
            prompt.setPositiveButton(R.string.media_open_settings, (dialog, which) -> {
                if (!canPrompt()) return;
                settingsCall = calls.incomingId();
                try {
                    microphoneSettings.launch(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", getPackageName(), null)));
                } catch (android.content.ActivityNotFoundException | SecurityException unavailable) {
                    settingsCall = 0;
                    android.widget.Toast.makeText(this, R.string.chat_voice_permission,
                            android.widget.Toast.LENGTH_SHORT).show();
                }
            });
        }
        microphoneDialog = prompt.show();
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        session = currentSession;
        if (session == null || (state != null && state.getLong(STATE_ACCOUNT, -1) != session.user)) {
            finish();
            return;
        }
        calls = new ViewModelProvider(this).get(ChatCallController.class);
        calls.bind(session);
        rooms = new ViewModelProvider(this).get(RoomController.class);
        showInitialScreen(state);
        bindTab(R.id.navCalls, CallsActivity.class);
        bindTab(R.id.navChat, ChatListActivity.class);
        bindTab(R.id.navGroups, GroupListActivity.class);
        bindTab(R.id.navProfile, ProfileActivity.class);
        showTabSelection(state == null ? getIntent() : null);
    }

    @Override protected void onNewIntent(@NonNull Intent intent) {
        super.onNewIntent(intent);
        showTabSelection(intent);
    }

    private void showTabSelection(Intent intent) {
        View tab = findViewById(R.id.navChat);
        if (tab != null && tab.getParent() instanceof NexaNavigationBar) {
            NexaNavigationBar bar = (NexaNavigationBar) tab.getParent();
            bar.selectFrom(intent == null ? View.NO_ID : intent.getIntExtra(NexaNavigationBar.FROM_TAB, View.NO_ID));
        }
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle state) {
        if (session != null) state.putLong(STATE_ACCOUNT, session.user);
        super.onSaveInstanceState(state);
    }

    private ChatThumbnails avatars;

    protected final void bindAvatar(android.widget.ImageView target, String name, long fileId) {
        if (avatars == null) avatars = new ChatThumbnails(session.data, session::isActive);
        avatars.avatar(target, name, fileId);
    }

    protected final void bindCover(long fileId) {
        android.widget.ImageView cover = findViewById(R.id.profileCover);
        ChatThumbnails.clear(cover);
        if (fileId <= 0) return;
        if (avatars == null) avatars = new ChatThumbnails(session.data, session::isActive);
        avatars.load(cover, Long.toString(fileId), true);
    }

    protected final void bindPersonAvatar(android.widget.ImageView view, String name, long fileId, long userId) {
        bindAvatar(view, name, fileId);
        bindAvatarLink(view, name, R.string.chat_profile, userId > 0 && userId != accountId()
                ? () -> PublicProfileActivity.forUser(this, userId) : null);
    }

    protected final void bindGroupAvatar(android.widget.ImageView view, String name, long fileId, long groupId) {
        bindAvatar(view, name, fileId);
        bindAvatarLink(view, name, R.string.group_ui_details_title,
                () -> GroupDetailActivity.intent(this, groupId));
    }

    final void bindDirectAvatar(android.widget.ImageView view, ConversationRow row) {
        bindAvatar(view, row.title, row.avatarId);
        bindAvatarLink(view, row.title, R.string.chat_profile,
                () -> PublicProfileActivity.forConversation(this, row.id));
    }

    final void bindAvatarLink(View view, String name, int label, Supplier<Intent> destination) {
        view.setOnClickListener(destination == null ? null : v -> {
            if (canPrompt()) startActivity(destination.get().addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
        });
        view.setClickable(destination != null);
        view.setFocusable(destination != null);
        view.setImportantForAccessibility(destination == null
                ? View.IMPORTANT_FOR_ACCESSIBILITY_NO : View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        view.setContentDescription(destination == null ? null : getString(label) + ", " + name);
    }

    protected final void bindScreenInsets() {
        ChatInsets.bind(findViewById(R.id.screenRoot));
    }

    private void bindTab(int id, Class<? extends ChatActivity> target) {
        View tab = findViewById(id);
        if (tab == null) return;
        tab.setSelected(getClass() == target);
        tab.setOnClickListener(view -> {
            if (getClass() != target && session == currentSession) {
                Intent next = new Intent(this, target)
                        .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                if (tab.getParent() instanceof NexaNavigationBar) {
                    next.putExtra(NexaNavigationBar.FROM_TAB, ((NexaNavigationBar) tab.getParent()).selectedId());
                }
                startActivity(next);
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

    protected final JSONObject putShared(String path, JSONObject body) throws Exception {
        return session.data.put(path, body);
    }

    protected final MediaFileSource mediaFiles() {
        return session.files;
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

    protected boolean usesChatEvents() {
        return usesDirectEvents();
    }

    // Default subscription for chat screens. Group conversations also subscribe to /ws.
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
        calls.attach();
        rooms.attach(this);
        if (this instanceof ChatListActivity) {
            PushCoordinator.get(this).onChatVisible(this, session.source);
        }
        if (usesChatEvents()) {
            session.realtime.start();
        } else {
            if (session.detachedCall == null) session.realtime.stop();
            refresh();
        }
    }

    @Override
    protected void onStop() {
        foreground = false;
        if (rooms != null) rooms.stop(isChangingConfigurations());
        if (microphoneDialog != null) {
            microphoneDialog.dismiss();
            microphoneDialog = null;
        }
        boolean rotating = isChangingConfigurations() && !isFinishing() && session != null
                && session == currentSession && calls != null && calls.isActive();
        boolean background = !rotating && !isFinishing() && session != null && session == currentSession
                && calls != null && calls.detachForBackground();
        if (calls != null) {
            if (rotating) calls.detachForRotation();
            else if (!background) calls.stop(currentSession == session);
        }
        if (session != null && session.detachedCall == null && displayed.get() == this) {
            session.realtime.stop();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (displayed.get() == this) {
            displayed.clear();
        }
        main.removeCallbacksAndMessages(null);
        if (avatars != null) avatars.close();
        network.shutdownNow();
        super.onDestroy();
    }

    void onChatConnected() {
        refresh();
    }

    static boolean friendsChanged(String type, JSONObject data) {
        return data != null && ("friend.removed".equals(type)
                || ("friend.request.updated".equals(type) && "ACCEPTED".equals(data.optString("status"))));
    }

    protected void onChatEvent(String type, JSONObject data) {}

    protected abstract void refresh();

    protected abstract void onConversationChanged(long conversationId);

    void onMessageResult(long conversationId, JSONObject saved, ChatOutbox.Failure failure) {
        if (saved != null) onConversationChanged(conversationId);
    }

    protected void onCallAudioChanged(boolean needsMicrophone) {}

    final void withMicrophone(Runnable action) {
        if (!canPrompt() || session.detachedCall != null || microphoneAction != null || microphoneDialog != null) {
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
