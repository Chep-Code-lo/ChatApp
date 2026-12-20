package com.example.chatapp.core.push;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Activity;
import android.app.Instrumentation;
import android.os.SystemClock;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import com.example.chatapp.chat.ChatActivity;
import com.example.chatapp.chat.ChatConversationActivity;
import com.example.chatapp.chat.PushRoomScreen;
import com.example.chatapp.core.storage.AuthSessionManager;
import com.example.chatapp.core.storage.AuthTestSessions;
import com.example.chatapp.core.storage.SessionManager;
import java.io.IOException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class PushRoomFlowTest {
    // These IDs differ by one and alias each other if parsed via double.
    private static final long A = 9007199254740992L;
    private static final long B = A + 1;
    private static final String ROOM = "/api/v1/conversations/" + A;
    // REST and WS return the same stored createdAt for each message, even on redelivery.
    private final Instant timelineStart = Instant.now().minusSeconds(60);
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final List<String> shown = new ArrayList<>();
    private final List<String> active = new ArrayList<>();
    private final OkHttpClient offline = new OkHttpClient.Builder()
            .dns(host -> { throw new AssertionError("Network disabled"); })
            .addInterceptor(chain -> respond(chain.request())).build();
    private SessionManager.Session owner;
    private PushCoordinator coordinator;
    private volatile boolean secondMessage;
    private volatile boolean synced;

    @Before public void login() throws Exception {
        AuthSessionManager sessions = AuthTestSessions.memory();
        var handle = sessions.login(sessions.beginLogin(), 42, "fixture", "refresh");
        PushApi api = new PushApi(sessions, offline, (manager, current, token) -> {
            throw new AssertionError("Unexpected renewal");
        });
        PushCoordinator.Notices notices = new PushCoordinator.Notices() {
            @Override public void requestOnce(Activity activity) { fail("Unexpected permission request"); }
            @Override public void show(PushEvent event, long lifetime, long accountId, JSONObject verified) {
                assertEquals(42, accountId);
                assertTrue(lifetime > 0);
                shown.add(event.key());
                active.add(event.key());
            }
            @Override public void clear() { active.clear(); }
            @Override public void cancel(String key) { active.remove(key); }
        };
        coordinator = new PushCoordinator(sessions, api, notices, runner.getTargetContext().getCacheDir().toPath());
        runner.runOnMainSync(() -> {
            owner = new SessionManager().bind(42, handle);
            coordinator.signedIn(owner, handle);
        });
    }

    @After public void clearSession() {
        runner.runOnMainSync(ChatActivity::clearSession);
    }

    @Test public void socketFirstInOtherRoomStillAllowsOneNoticeAndSameRoomMergesOnce() throws Exception {
        exercise(true);
    }

    @Test public void pushFirstInOtherRoomSurvivesSocketAndSameRoomSyncsOverRest() throws Exception {
        exercise(false);
    }

    @Test public void latePushAfterLeavingRoomIsSuppressedOnlyForTheFullSocketMessage() throws Exception {
        try (var screen = PushRoomScreen.open(owner, offline, A)) {
            awaitRows(screen, 1);
            secondMessage = true;
            socket(screen, A, 21);
            awaitRows(screen, 2);
            JSONObject incomplete = new JSONObject().put("conversationId", Long.toString(A)).put("messageId", "23");
            screen.onActivity(host -> coordinator.realtime(owner, "message.created", incomplete));
        }
        receive(A, 21);
        receive(A, 23);
        assertOnlyNotice(A, 23);
    }

    private void exercise(boolean socketFirst) throws Exception {
        try (var screen = PushRoomScreen.open(owner, offline, A)) {
            awaitRows(screen, 1);
            if (socketFirst) socket(screen, B, 22);
            receive(B, 22);
            if (!socketFirst) socket(screen, B, 22);
            socket(screen, B, 22);
            receive(B, 22);
            assertOnlyNotice(B, 22);
            awaitRows(screen, 1);

            secondMessage = true;
            if (socketFirst) socket(screen, A, 21);
            receive(A, 21);
            // In the push-first case, wait for the debounced REST sync before sending any A socket event.
            awaitRows(screen, 2);
            socket(screen, A, 21);
            receive(A, 21);
            awaitRows(screen, 2);
            assertOnlyNotice(B, 22);
        }
    }

    private void assertOnlyNotice(long room, long id) {
        List<String> expected = List.of("m:" + room + ":" + id);
        runner.runOnMainSync(() -> {
            assertEquals(expected, shown);
            assertEquals(expected, active);
        });
    }

    private void receive(long room, long id) {
        coordinator.receive(PushEvent.parse(Map.of("type", "message.created",
                "conversationId", Long.toString(room), "messageId", Long.toString(id))));
        runner.waitForIdleSync();
    }

    private void socket(ActivityScenario<ChatConversationActivity> screen, long room, long id) throws Exception {
        JSONObject dto = new JSONObject(message(room, id));
        screen.onActivity(host -> {
            coordinator.realtime(owner, "message.created", dto);
            PushRoomScreen.created(host, dto);
        });
    }

    private void awaitRows(ActivityScenario<ChatConversationActivity> screen, int expected) {
        long end = SystemClock.uptimeMillis() + 20_000;
        AtomicBoolean ready = new AtomicBoolean();
        while (SystemClock.uptimeMillis() < end) {
            screen.onActivity(host -> {
                RecyclerView list = host.findViewById(R.id.chatMessagesList);
                var rows = list.getAdapter();
                if (!list.isShown() || list.hasPendingAdapterUpdates() || rows.getItemCount() < expected
                        || (expected == 2 && !synced)) return;
                assertEquals(expected, rows.getItemCount());
                assertEquals(20L, rows.getItemId(0));
                if (expected == 2) assertEquals(21L, rows.getItemId(1));
                ready.set(true);
            });
            if (ready.get()) return;
            SystemClock.sleep(40);
        }
        fail("Timed out waiting for " + expected + " confirmed messages");
    }

    private String message(long room, long id) {
        return "{\"conversationId\":\"" + room + "\",\"messageId\":\"" + id + "\","
                + "\"sender\":{\"userId\":\"3\",\"displayName\":\"Lan\"},\"type\":\"TEXT\","
                + "\"text\":\"Message " + id + "\",\"attachments\":[],\"createdAt\":\"" + timelineStart.plusSeconds(id) + "\"}";
    }

    private Response respond(Request request) throws IOException {
        assertEquals("Bearer fixture", request.header("Authorization"));
        String path = request.url().encodedPath();
        int status = 200;
        String body;
        if (path.equals(ROOM)) {
            body = "{\"conversationId\":\"" + A + "\",\"name\":\"Room A\",\"type\":\"DIRECT\","
                    + "\"members\":[{\"userId\":\"42\",\"lastReadMessageId\":\"20\"},{\"userId\":\"3\"}]}";
        } else if (path.equals(ROOM + "/messages")) {
            String after = request.url().queryParameter("after");
            if (after == null) {
                body = "{\"items\":[" + message(A, 20) + "],\"syncCursor\":\"s20\",\"hasMore\":false}";
            } else if (secondMessage && "s20".equals(after)) {
                synced = true;
                body = "{\"items\":[" + message(A, 21) + "],\"syncCursor\":\"s21\",\"hasMore\":false}";
            } else {
                body = "{\"items\":[],\"hasMore\":false}";
            }
        } else if (path.equals(ROOM + "/read") && request.method().equals("PUT")) {
            status = 204;
            body = "";
        } else if (path.equals("/api/v1/messages/21")) {
            body = message(A, 21);
        } else if (path.equals("/api/v1/messages/22")) {
            body = message(B, 22);
        } else if (path.equals("/api/v1/messages/23")) {
            body = message(A, 23);
        } else {
            throw new IOException("Unexpected request " + path);
        }
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
                .message("fixture").body(ResponseBody.create(body, null)).build();
    }
}
