package com.example.chatapp.core.push;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import com.example.chatapp.chat.ChatActivity;
import com.example.chatapp.core.storage.AndroidSessions;
import com.example.chatapp.core.storage.AuthSessionManager;
import com.example.chatapp.core.storage.SessionManager;
import java.nio.file.Path;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.json.JSONObject;

/** One process-wide bridge between the verified login, the FCM worker and the Chat main thread. */
public final class PushCoordinator {
    interface Notices {
        void requestOnce(Activity activity);
        void show(PushEvent event, long lifetime, long accountId, JSONObject verified);
        void cancel(String key);
        void clear();
    }

    private static PushCoordinator instance;

    public static synchronized PushCoordinator get(Context context) {
        if (instance == null) instance = new PushCoordinator(context.getApplicationContext());
        return instance;
    }

    private final Handler main = new Handler(Looper.getMainLooper());
    private final AuthSessionManager sessions;
    private final Notices notifications;
    private final PushRegistration registration;
    private final PushVerifier verifier;
    private static final int HISTORY_LIMIT = 256;
    // Main thread only. A non-null value identifies a message notice that may still be posted.
    private final LinkedHashMap<String, PushEvent> handled = new LinkedHashMap<>();
    private final LinkedHashMap<Long, Long> readThrough = new LinkedHashMap<>();
    // A remove or replacement on WS invalidates a slower lookup for the same reaction.
    private final LinkedHashMap<String, String> latestReaction = new LinkedHashMap<>();
    private SessionManager.Session bound;
    private AuthSessionManager.Handle coldNoticeOwner;
    private volatile boolean signedOut;
    private Target pending;

    public enum CallAction { OPEN, ANSWER, DECLINE }

    public static final class Target {
        public final long conversation, id;
        public final boolean room;
        public final boolean friendRequest;
        public final CallAction action;
        private final long owner, until;

        private Target(Intent tap) {
            owner = tap.getLongExtra("owner", 0);
            conversation = tap.getLongExtra("conversation", -1);
            room = tap.getBooleanExtra("room", false);
            friendRequest = tap.getBooleanExtra("friendRequest", false);
            String response = tap.getStringExtra("response");
            action = CallAction.ANSWER.name().equals(response) ? CallAction.ANSWER
                    : CallAction.DECLINE.name().equals(response) ? CallAction.DECLINE : CallAction.OPEN;
            id = tap.getLongExtra("resource", 0);
            until = tap.getLongExtra("until", 0);
        }

        public boolean stillRinging(JSONObject detail) {
            if (friendRequest || conversation != 0 || until <= System.currentTimeMillis()) return false;
            PushEvent event = PushEvent.incoming(room, id, "");
            return event.verifiedLifetime(detail, owner, Instant.now()) > 0;
        }
    }

    void tapped(Intent tap) {
        Target target = new Target(tap);
        pending = target.owner > 0 && target.id > 0 && target.conversation >= 0 ? target : null;
    }

    public void clearTarget() {
        pending = null;
    }

    public Target peekTarget(Supplier<String> source) {
        if (pending == null || bound == null || bound != source) return null;
        if (signedOut || bound.get() == null || pending.owner != bound.accountId
                || pending.until <= System.currentTimeMillis()) pending = null;
        return pending;
    }

    public Target takeTarget(Supplier<String> source) {
        Target target = peekTarget(source);
        if (target != null) pending = null;
        return target;
    }

    private PushCoordinator(Context app) {
        this(AndroidSessions.get(app), new PushApi(AndroidSessions.get(app)),
                new PushNotifications(app), app.getNoBackupFilesDir().toPath());
    }

    PushCoordinator(AuthSessionManager sessions, PushApi api, Notices notifications, Path directory) {
        this.sessions = sessions;
        this.notifications = notifications;
        registration = new PushRegistration(main, sessions, new DeviceRegistration(directory, api), () -> signedOut);
        verifier = new PushVerifier(main, sessions, api, () -> signedOut, this::deliver);
    }

    public void signedIn(SessionManager.Session session, AuthSessionManager.Handle owner) {
        if (sessions.currentHandle() != owner || session.accountId != owner.accountId || owner.get() == null) return;
        if (bound != session) {
            registration.invalidate();
            if (bound != null) clearTarget();
            // Cold FCM may already have posted for the login now being restored.
            if (bound != null || coldNoticeOwner != owner) {
                handled.clear();
                notifications.clear();
            }
            coldNoticeOwner = null;
            latestReaction.clear();
            verifier.clear();
            readThrough.clear();
            bound = session;
        }
        signedOut = false;
    }

    public void signedOut(SessionManager.Session session) {
        if (bound != session) return;
        signedOut = true;
        clearTarget();
        registration.invalidate();
        bound = null;
        coldNoticeOwner = null;
        handled.clear();
        latestReaction.clear();
        verifier.clear();
        readThrough.clear();
        notifications.clear();
        registration.forget();
        // The backend removes the device link when Auth revokes this session.
    }

    public void onChatVisible(Activity activity, Supplier<String> source) {
        if (bound == null || source != bound || bound.get() == null) return;
        AuthSessionManager.Handle owner = sessions.currentHandle();
        if (owner == null || owner.accountId != bound.accountId) return;
        notifications.requestOnce(activity);
        if (!com.google.firebase.FirebaseApp.getApps(activity).isEmpty())
            registration.refresh(owner);
    }

    void newToken(String token) { registration.newToken(token); }

    @androidx.annotation.WorkerThread
    void receive(PushEvent event) { verifier.receive(event); }

    private void deliver(AuthSessionManager.Handle owner, PushEvent event, JSONObject detail, JSONObject verified) {
        long lifetime = event.verifiedLifetime(detail, owner.accountId, Instant.now());
        if (event.friendRequest()) {
            if (lifetime == 0) {
                if (event.dismiss) handledByChat(event.key());
                return;
            }
            if (event.dismiss || !remember(event.key())) return;
            if (bound == null) coldNoticeOwner = owner;
            notifications.show(event, lifetime, owner.accountId, verified);
            return;
        }
        if (lifetime == 0) {
            if (event.call) handledByChat(event.key());
            return;
        }
        if (event.dismiss) return;
        if (event.reaction()) {
            if (!remember(event.eventId)) return;
            if (bound != null && ChatActivity.viewingConversation(bound, event.conversationId)) return;
            remember(event.key());
            handled.put(event.key(), event);
            notifications.show(event, lifetime, owner.accountId, verified);
            return;
        }
        if (!event.call && event.id <= readThrough.getOrDefault(event.conversationId, 0L)) return;
        if (!remember(event.key())) return;
        if (bound == null) coldNoticeOwner = owner;
        if (bound != null && bound.get() != null && bound.accountId == owner.accountId) {
            if (event.room) ChatActivity.onVerifiedRoom(bound, event.id);
            else if (ChatActivity.onVerifiedPush(bound, event.call ? event.id : 0, event.conversationId)
                    && !event.call) return;
        }
        if (!event.call) handled.put(event.key(), event);
        notifications.show(event, lifetime, owner.accountId, verified);
    }

    /** WS delivery for another room must neither consume a future push nor cancel a posted one. */
    public void realtime(Supplier<String> source, String type, JSONObject data) {
        realtime(source, type, data, null);
    }

    public void realtime(Supplier<String> source, String type, JSONObject data, String eventId) {
        if (source != bound || bound == null || bound.get() == null || data == null || type == null) return;
        switch (type) {
            case "friend.request.created": {
                JSONObject sender = data.optJSONObject("sender");
                if (sender == null) return;
                PushEvent invite = PushEvent.invitation(PushEvent.contactId(data.opt("requestId")),
                        PushEvent.contactId(sender.opt("userId")), false);
                if (invite == null || invite.actor == bound.accountId || handled.containsKey(invite.key())) return;
                AuthSessionManager.Handle login = sessions.currentHandle();
                if (login != null && login.accountId == bound.accountId) verifier.lookup(login, invite);
                break;
            }
            case "friend.request.updated":
                long requestId = PushEvent.contactId(data.opt("requestId"));
                if (requestId > 0) handledByChat("friend:" + requestId);
                break;
            case "message.reaction.updated":
                PushEvent reaction = PushEvent.reaction(eventId, PushEvent.id(data.opt("conversationId")),
                        PushEvent.id(data.opt("messageId")), PushEvent.id(data.opt("userId")));
                if (reaction == null || reaction.actor == bound.accountId || !data.has("emoji")) return;
                String previous = latestReaction.put(reaction.key(), eventId);
                if (latestReaction.size() > HISTORY_LIMIT) latestReaction.remove(latestReaction.keySet().iterator().next());
                if (previous != null && !previous.equals(eventId)) remember(previous);
                if (handled.containsKey(eventId)) return;
                if (data.isNull("emoji") || ChatActivity.viewingConversation(source, reaction.conversationId)) {
                    remember(eventId);
                    handledByChat(reaction.key());
                    return;
                }
                AuthSessionManager.Handle owner = sessions.currentHandle();
                if (owner != null && owner.accountId == bound.accountId) verifier.lookup(owner, reaction);
                break;
            case "message.created":
                long conversation = PushEvent.id(data.opt("conversationId"));
                long message = PushEvent.id(data.opt("messageId"));
                if (conversation > 0 && message > 0 && ChatActivity.displaysMessage(source, data)) {
                    handledByChat("m:" + conversation + ":" + message);
                }
                break;
            case "conversation.read":
                if (PushEvent.id(data.opt("userId")) == bound.accountId) {
                    messagesRead(source, PushEvent.id(data.opt("conversationId")),
                            PushEvent.id(data.opt("lastReadMessageId")));
                }
                break;
            case "room.changed":
                if (!"RINGING".equals(data.optString("status")) && !"CONNECTED".equals(data.optString("status"))) {
                    roomHandled(source, PushEvent.id(data.opt("roomId")));
                }
                break;
            case "call.accepted":
            case "call.rejected":
            case "call.cancelled":
            case "call.connected":
            case "call.ended":
                callHandled(source, PushEvent.id(data.opt("callId")));
                break;
        }
    }

    public void roomOpened(Supplier<String> source, long conversation) {
        if (bound == null || source != bound || conversation <= 0) return;
        for (Map.Entry<String, PushEvent> entry : handled.entrySet()) {
            PushEvent event = entry.getValue();
            if (event != null && event.reaction() && event.conversationId == conversation) {
                notifications.cancel(entry.getKey());
                entry.setValue(null);
            }
        }
    }

    /** Use only a server-confirmed read marker for the signed-in account, including its other devices. */
    public void messagesRead(Supplier<String> source, long conversation, long marker) {
        if (bound == null || source != bound || bound.get() == null || conversation <= 0
                || marker <= readThrough.getOrDefault(conversation, 0L)) return;
        readThrough.put(conversation, marker);
        if (readThrough.size() > HISTORY_LIMIT) readThrough.remove(readThrough.keySet().iterator().next());
        for (Map.Entry<String, PushEvent> entry : handled.entrySet()) {
            PushEvent event = entry.getValue();
            if (event != null && !event.reaction() && event.conversationId == conversation && event.id <= marker) {
                notifications.cancel(entry.getKey());
                entry.setValue(null);
            }
        }
    }

    /** A REST snapshot fetched by the foreground call controller can arrive before FCM. */
    public void ringing(Supplier<String> source, JSONObject detail, boolean room, String caller) {
        if (bound == null || source != bound || bound.get() == null || detail == null) return;
        long id = PushEvent.id(detail.opt(room ? "roomId" : "callId"));
        if (id == 0) return;
        PushEvent event = PushEvent.incoming(room, id, caller);
        long lifetime = event.verifiedLifetime(detail, bound.accountId, Instant.now());
        if (lifetime > 0 && remember(event.key())) notifications.show(event, lifetime, bound.accountId, detail);
    }

    public void roomHandled(Supplier<String> source, long id) {
        if (bound != null && bound == source && id > 0) handledByChat("room:" + id);
    }

    public void callHandled(Supplier<String> source, long id) {
        if (bound != null && bound == source && id > 0) handledByChat("c:" + id);
    }

    private void handledByChat(String key) {
        if (!remember(key)) handled.put(key, null);
        notifications.cancel(key);
    }

    private boolean remember(String key) {
        if (handled.containsKey(key)) return false;
        handled.put(key, null);
        if (handled.size() > HISTORY_LIMIT) handled.remove(handled.keySet().iterator().next());
        return true;
    }
}
