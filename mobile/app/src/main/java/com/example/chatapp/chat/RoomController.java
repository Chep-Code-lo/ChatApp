package com.example.chatapp.chat;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.widget.Toast;
import androidx.lifecycle.ViewModel;
import com.example.chatapp.R;
import com.example.chatapp.core.push.PushCoordinator;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.webrtc.PeerConnection.IceServer;
import org.webrtc.VideoTrack;

/** One authenticated endpoint per participant, one connection for each pair in the room. */
public final class RoomController extends ViewModel {
    private static final String ROOT = "/call-rooms";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<Long,DirectVoicePeer> peers = new HashMap<>();
    private final Map<Long,VideoTrack> remote = new HashMap<>();
    private final RoomMediaState links = new RoomMediaState();
    private final List<JSONObject> pending = new ArrayList<>();
    private final RoomTiles tiles = new RoomTiles();
    private ChatActivity host() {
        ChatActivity current = login == null ? null : login.visibleScreen();
        return current != null && current.rooms == this ? current : null;
    }
    private ChatActivity.Session login;
    private CallSheet sheet;
    private JSONObject snapshot;
    private RoomMedia media;
    private List<IceServer> servers;
    private okhttp3.Call fetching;
    private volatile long epoch;
    private long id, connectedSince, lastResponse;
    private boolean joining, consent, video, reported;
    private final Runnable mediaLost = () -> {
        if (consent && links.lostAll()) fail(R.string.chat_call_failed);
    };

    private void checkMedia() {
        if (!links.lostAll()) main.removeCallbacks(mediaLost);
        else if (!main.hasCallbacks(mediaLost)) main.postDelayed(mediaLost, 15_000);
    }

    private final Runnable heartbeat = this::ping;
    private final Runnable timeout = () -> finish(false);
    private final Runnable abandoned = () -> finish(true);

    boolean active() { return joining || id != 0; }

    void attach(ChatActivity activity) {
        main.removeCallbacks(abandoned);
        if (login != null && login != activity.session) finish(false);
        login = activity.session;
        if (snapshot != null) {
            if (media != null) reconcile();
            draw(true);
            if (consent) prepare();
        }
    }

    void stop(boolean rotating) {
        if (!rotating) finish(true);
        else {
            dismiss();
            if (active()) main.postDelayed(abandoned,10_000);
        }
    }

    @Override protected void onCleared() { stop(false); }

    private boolean available() {
        return host() != null && login.detachedCall == null;
    }

    void start(long conversation, boolean withVideo) {
        if (!available() || host().calls.isActive() || conversation <= 0) return;
        host().withMedia(withVideo, () -> {
            if (!available() || host().calls.isActive()) return;
            video = withVideo;
            String key = UUID.randomUUID().toString();
            join(conversation, () -> login.data.postShared(ROOT,ChatData.object("conversationId",conversation,
                    "media",video ? "VIDEO" : "AUDIO","clientCallId",key)));
        });
    }

    void notification(JSONObject detail, PushCoordinator.CallAction action) {
        if (!available() || joining || consent || host().calls.isActive()) return;
        apply(detail);
        if (id == 0 || id != detail.optLong("roomId") || sheet == null) return;
        if (action == PushCoordinator.CallAction.ANSWER) accept();
        if (action == PushCoordinator.CallAction.DECLINE) hangUp();
    }

    private void hangUp() {
        if (!consent && !joining && host() != null) {
            PushCoordinator.get(host()).roomHandled(login.source, id);
            leave(login,id,"decline");
        }
        finish(true);
    }

    private void accept() {
        long room = id;
        if (joining || consent || room == 0 || !available()) return;
        host().withMedia(video, () -> {
            if (!available() || joining || consent || room != id) return;
            PushCoordinator.get(host()).roomHandled(login.source, room);
            join(snapshot.optLong("conversationId"),() -> login.data.postShared(ROOT+"/"+room+"/join",new JSONObject()));
        });
    }

    private void join(long chat, ChatActivity.Work<JSONObject> task) {
        joining = true;
        main.removeCallbacks(timeout);
        host().onCallAudioChanged(true);
        execute(task, result -> {
            joining = false;
            if (result == null || result.optLong("conversationId") != chat || result.optLong("roomId") <= 0
                    || (id != 0 && result.optLong("roomId") != id) || !result.optBoolean("selected")
                    || !(video ? "VIDEO" : "AUDIO").equals(result.optString("media"))) {
                fail(R.string.chat_call_failed);
                return;
            }
            consent = true;
            id = result.optLong("roomId");
            lastResponse = SystemClock.elapsedRealtime();
            main.postDelayed(heartbeat,10_000);
            apply(result);
        }, error -> {
            joining = false;
            fail(error instanceof ChatData.ApiError && "ROOM_FULL".equals(((ChatData.ApiError)error).code)
                    ? R.string.rtc_full : R.string.chat_call_unavailable);
        }, true);
    }

    // Serialize changes and snapshots. A join completing after hangup must release its server slot.
    private void execute(ChatActivity.Work<JSONObject> operation, Consumer<JSONObject> success,
                         Consumer<Exception> failure, boolean entering) {
        long token = epoch;
        ChatActivity.Session owner = login;
        try {
            owner.callWork.execute(owner.guard.ifActive(() -> {
                try {
                    if (epoch != token) return;
                    JSONObject value = operation.run();
                    main.post(() -> {
                        if (epoch == token && owner.isActive()) success.accept(value);
                        else if (entering && value != null && value.optBoolean("selected"))
                            leave(owner,value.optLong("roomId"),"leave");
                    });
                } catch (Exception e) {
                    main.post(() -> { if (epoch == token && owner.isActive()) failure.accept(e); });
                }
            }));
        } catch (RejectedExecutionException stopped) { finish(false); }
    }

    void refresh() {
        if (!available() || joining) return;
        if (id != 0) { detail(id); return; }
        if (host().calls.isActive()) return;
        execute(() -> login.data.getShared(ROOT+"/active"), result -> {
            if (result != null && !active()) apply(result.optJSONObject("room"));
        }, ignored -> {},false);
    }

    void event(String type, JSONObject event) {
        long room = event.optLong("roomId");
        if (room <= 0 || !available()) return;
        if ("room.signal".equals(type)) {
            if (room != id && !joining) return;
            if (!deliver(event) && pending.size() < CallSignalPolicy.MAX_PENDING) pending.add(event);
            return;
        }
        if (!"room.changed".equals(type) && !"room.incoming".equals(type)) return;
        if (!live(event)) {
            if (id == room) finish(false);
            host().refreshCallHistory();
        } else if (!joining && (id == room || (!host().calls.isActive() && "room.incoming".equals(type)
                && event.optLong("callerId") != login.user))) detail(room);
    }

    private static boolean live(JSONObject value) {
        return "RINGING".equals(value.optString("status")) || "CONNECTED".equals(value.optString("status"));
    }

    void incoming(long room) {
        if (room > 0 && available() && !joining && !host().calls.isActive() && (id == 0 || id == room)) {
            detail(room);
        }
    }

    private void detail(long room) {
        execute(() -> login.data.getShared(ROOT+"/"+room), result -> {
            if (!joining && result != null && result.optLong("roomId") == room) apply(result);
        }, e -> {
            if (room == id && e instanceof ChatData.ApiError && ((ChatData.ApiError)e).status == 404) finish(false);
        },false);
    }

    private void apply(JSONObject result) {
        if (result == null || !login.isActive() || result.optLong("roomId") <= 0) return;
        long room = result.optLong("roomId");
        if (id != 0 && room != id) return;
        if (host() != null && (!live(result) || !"INVITED".equals(result.optString("membership")))) {
            PushCoordinator.get(host()).roomHandled(login.source, room);
        }
        if (!live(result)) { if (room == id) finish(false); return; }
        if (!consent) {
            // A session owned by the same account on another device is not permission to capture here.
            if (!"INVITED".equals(result.optString("membership"))) {
                if (id == room) finish(false);
                return;
            }
            if (!available() || (id == 0 && host().calls.isActive())) return;
            if (id == 0) {
                long remaining;
                try {
                    remaining = Instant.parse(result.getString("createdAt")).toEpochMilli()+30_000-System.currentTimeMillis();
                } catch (Exception invalid) { return; }
                if (remaining <= 0) return;
                main.postDelayed(timeout, Math.min(remaining,30_000));
                PushCoordinator.get(host()).ringing(login.source, result, true, "");
            }
        } else if (!result.optBoolean("selected") || !"JOINED".equals(result.optString("membership"))) {
            finish(false);
            return;
        }
        id = room;
        video = "VIDEO".equals(result.optString("media"));
        boolean changed = snapshot == null || !snapshot.optString("participants").equals(result.optString("participants"));
        snapshot = result;
        if (consent && connectedSince == 0 && "CONNECTED".equals(result.optString("status"))) {
            connectedSince = SystemClock.elapsedRealtime();
        }
        if (consent && media != null && changed) reconcile();
        if (snapshot == null) return;
        draw(changed);
        if (consent) prepare();
    }

    private void ping() {
        if (!consent || !login.isActive()) { finish(false); return; }
        if (SystemClock.elapsedRealtime()-lastResponse > 32_000) { fail(R.string.chat_call_failed); return; }
        main.postDelayed(heartbeat,10_000);
        change(links.connected() && !reported ? "connected" : "heartbeat");
    }

    private void change(String action) {
        long room = id;
        execute(() -> login.data.postShared(ROOT+"/"+room+"/"+action,new JSONObject()), result -> {
            if (room != id || result == null) return;
            lastResponse = SystemClock.elapsedRealtime();
            if ("connected".equals(action)) reported = true;
            apply(result);
        }, error -> {
            if (error instanceof ChatData.ApiError && ((ChatData.ApiError)error).status < 500) finish(false);
        },false);
    }

    private void prepare() {
        if (media != null || fetching != null || !available()) return;
        try {
            if (CallIceServers.usable(login.iceServers,login.user,Instant.now().getEpochSecond())) {
                open(login.iceServers);
                return;
            }
            okhttp3.Call request = login.data.iceServers();
            fetching = request;
            CallIceServers.fetch(request,login.user,ice -> main.post(() -> {
                if (fetching != request) return;
                fetching = null;
                if (!available() || !consent) return;
                if (CallIceServers.usable(ice,login.user,Instant.now().getEpochSecond())) open(ice);
                else fail(R.string.chat_call_failed);
            }));
        } catch (Exception error) { fail(R.string.chat_call_failed); }
    }

    private void open(List<IceServer> ice) {
        try {
            servers = ice;
            media = new RoomMedia(host(),video);
            reconcile();
            draw(true);
        } catch (RuntimeException error) { fail(R.string.chat_call_failed); }
    }

    private void reconcile() {
        JSONArray roster = snapshot.optJSONArray("participants");
        if (roster == null || roster.length() > 6) { fail(R.string.chat_call_failed); return; }
        Set<Long> others = new HashSet<>();
        for (int i = 0; i < roster.length(); i++) {
            JSONObject person = roster.optJSONObject(i);
            if (person != null && person.optLong("userId") > 0) others.add(person.optLong("userId"));
        }
        if (!others.remove(login.user)) { finish(false); return; }
        tiles.clear();
        for (long old : new ArrayList<>(peers.keySet())) {
            if (others.contains(old)) continue;
            remote.remove(old);
            links.remove(old);
            peers.remove(old).close();
        }
        if (host() == null) return;
        try {
            for (long user : others) {
                if (peers.containsKey(user)) continue;
                DirectVoicePeer peer = new DirectVoicePeer(host(),main,new Link(user),servers);
                peers.put(user,peer);
                peer.open(login.user < user,media.factory,media.microphone,media.video);
            }
            pending.removeIf(this::deliver);
            checkMedia();
        } catch (RuntimeException error) { fail(R.string.chat_call_failed); }
    }

    private boolean deliver(JSONObject event) {
        if (id == 0) return false;
        if (id != event.optLong("roomId")) return true;
        DirectVoicePeer peer = peers.get(event.optLong("sender"));
        if (peer == null) return false;
        peer.receive(event.optString("kind"),event.optString("payload"));
        return true;
    }

    private final class Link implements DirectVoicePeer.Events {
        final long user;
        Link(long user) { this.user = user; }

        @Override public void audioChanged() { controls(); }

        @Override public void signal(String kind, String payload) {
            long room = id;
            execute(() -> login.data.postShared(ROOT+"/"+room+"/signal",
                    ChatData.object("target",user,"kind",kind,"payload",payload)), ignored -> {}, error -> {
                if (room == id && peers.containsKey(user) && !"ICE".equals(kind)) {
                    if (!links.connected()) media(false);
                    else detail(room);
                }
            },false);
        }

        @Override public void media(boolean connected) {
            if (!peers.containsKey(user)) return;
            if (connected) {
                links.connected(user);
                checkMedia();
                if (!reported) change("connected");
            } else {
                if (links.failed(user)) {
                    DirectVoicePeer peer = peers.get(user);
                    if (peer != null) peer.recoverRoomMedia(login.user < user);
                }
                checkMedia();
            }
        }

        @Override public void video(VideoTrack track) {
            remote.put(user,track);
            redrawTiles();
        }
    }

    private void draw(boolean changed) {
        if (!available() || snapshot == null) return;
        boolean fresh = sheet == null;
        if (fresh) {
            sheet = new CallSheet(host());
            sheet.findViewById(R.id.mediaCallMicButton).setOnClickListener(v -> {
                if (media != null) media.microphone.setEnabled(!media.microphone.enabled());
                controls();
            });
            sheet.findViewById(R.id.mediaCallSpeakerButton).setOnClickListener(v -> {
                if (media != null) media.speaker(!media.loud());
                main.postDelayed(this::controls,300);
            });
            sheet.findViewById(R.id.rtcCameraButton).setOnClickListener(v -> {
                if (media != null) media.toggleVideo();
                controls();
                redrawTiles();
            });
            sheet.findViewById(R.id.rtcFlipButton).setOnClickListener(v -> {
                if (media != null) media.flip(() -> main.post(this::redrawTiles));
            });
        }
        JSONArray roster = snapshot.optJSONArray("participants");
        boolean alone = roster == null || roster.length() < 2;
        if (fresh || changed) {
            long avatar = 0;
            if (roster != null) for (int i=0; i<roster.length(); i++) {
                JSONObject person = roster.optJSONObject(i);
                if (person != null && person.optLong("userId") == snapshot.optLong("callerId")
                        && person.optLong("userId") != login.user) avatar = person.optLong("avatarFileId");
            }
            sheet.identity(snapshot.optString("title"),avatar);
        }
        sheet.state(video,!consent,media != null,!consent ? R.string.chat_call_incoming
                : connectedSince > 0 ? 0 : alone ? R.string.chat_call_outgoing : R.string.chat_call_connecting,
                connectedSince,this::accept,this::hangUp);
        if (fresh || changed) redrawTiles();
        controls();
    }

    private void redrawTiles() {
        if (sheet != null && snapshot != null && host() != null)
            tiles.show(host(),sheet,snapshot.optJSONArray("participants"),media,remote);
    }

    private void controls() {
        if (sheet == null || media == null) return;
        boolean mic = media.microphone.enabled(), loud = media.loud();
        sheet.label(R.id.mediaCallMicButton,R.id.mediaCallMicLabel,
                mic ? R.string.media_mic_on : R.string.media_mic_off,!mic);
        sheet.label(R.id.mediaCallSpeakerButton,R.id.mediaCallSpeakerLabel,
                loud ? R.string.media_speaker_on : R.string.media_speaker_off,loud);
        if (video) {
            boolean enabled = media.video.enabled();
            sheet.label(R.id.rtcCameraButton,R.id.rtcCameraLabel,
                    enabled ? R.string.media_camera_on : R.string.media_camera_off,!enabled);
            sheet.findViewById(R.id.rtcFlipButton).setEnabled(enabled);
        }
    }

    private void fail(int reason) {
        if (available()) Toast.makeText(host(),reason,Toast.LENGTH_SHORT).show();
        finish(true);
    }

    private void dismiss() {
        tiles.clear();
        if (sheet != null) sheet.dismiss();
        sheet = null;
    }

    private void leave(ChatActivity.Session owner, long room, String action) {
        if (room == 0 || !owner.isActive()) return;
        try {
            owner.callWork.execute(owner.guard.ifActive(() -> {
                try {
                    owner.data.postShared(ROOT+"/"+room+"/"+action,new JSONObject());
                    main.post(() -> {
                        ChatActivity visible = owner.visibleScreen();
                        if (visible != null) visible.refreshCallHistory();
                    });
                } catch (Exception ignored) { /* The server also expires abandoned endpoints. */ }
            }));
        } catch (RejectedExecutionException ignored) { /* Already signed out. */ }
    }

    private void finish(boolean notify) {
        epoch++;
        main.removeCallbacks(heartbeat);
        main.removeCallbacks(mediaLost);
        main.removeCallbacks(timeout);
        main.removeCallbacks(abandoned);
        if (notify && consent) leave(login,id,"leave");
        dismiss();
        if (fetching != null) fetching.cancel();
        fetching = null;
        for (DirectVoicePeer peer : peers.values()) peer.close();
        peers.clear();
        remote.clear();
        pending.clear();
        links.clear();
        if (media != null) media.close();
        media = null;
        servers = null;
        snapshot = null;
        boolean wasActive = active();
        joining = consent = reported = false;
        id = connectedSince = 0;
        if (host() != null && wasActive) host().onCallAudioChanged(false);
    }
}
