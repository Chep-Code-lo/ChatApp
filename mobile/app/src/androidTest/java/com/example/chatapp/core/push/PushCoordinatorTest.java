package com.example.chatapp.core.push;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Instrumentation;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.core.storage.AuthSessionManager;
import com.example.chatapp.core.storage.AuthTestSessions;
import com.example.chatapp.core.storage.SessionManager;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class PushCoordinatorTest {
    private static final String ID = "9007199254740993";
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final AuthSessionManager sessions = AuthTestSessions.memory();
    private final SessionManager navigation = new SessionManager();
    private final List<String> puts = new ArrayList<>();
    private final List<String> shown = new ArrayList<>();
    private final PushEvent call = PushEvent.parse(Map.of("callId", ID, "callerName", "Fixture"));
    private final PushEvent message = PushEvent.parse(Map.of("type", "message.created",
            "messageId", ID, "conversationId", "15"));
    private SessionManager.Session bound;
    private PushCoordinator coordinator;
    private PushApi api;
    private Path directory;
    private int status = 204;
    private int reads;
    private String state = "RINGING";

    private final PushCoordinator.Notices notices = new PushCoordinator.Notices() {
        @Override public void requestOnce(Activity activity) { fail("No permission prompt in background"); }
        @Override public void show(PushEvent event, long lifetime, long accountId) {
            assertEquals(42, accountId);
            assertTrue(lifetime > 0);
            shown.add(event.key());
        }
        @Override public void clear() { shown.clear(); }
        @Override public void cancel(String key) { shown.remove(key); }
    };

    @Before public void setUp() throws Exception {
        directory = Files.createTempDirectory(runner.getTargetContext().getCacheDir().toPath(), "push-test-");
        OkHttpClient client = new OkHttpClient.Builder()
                .dns(host -> { throw new AssertionError("Network disabled"); })
                .addInterceptor(chain -> {
                    String path = chain.request().url().encodedPath();
                    Response.Builder reply = new Response.Builder().request(chain.request())
                            .protocol(Protocol.HTTP_1_1).message("fixture");
                    if ("PUT".equals(chain.request().method())) {
                        puts.add(path);
                        return reply.code(status).body(ResponseBody.create("", null)).build();
                    }
                    reads++;
                    String detail = path.equals("/api/v1/calls/" + ID)
                            ? "{\"callId\":\"" + ID + "\",\"callerId\":\"3\",\"calleeId\":\"42\","
                            + "\"status\":\"" + state + "\",\"expiresAt\":\"" + Instant.now().plusSeconds(20) + "\"}"
                            : "{\"messageId\":\"" + ID + "\",\"conversationId\":\"15\","
                            + "\"sender\":{\"userId\":\"3\"},\"createdAt\":\"" + Instant.now() + "\"}";
                    return reply.code(200).body(ResponseBody.create(detail, null)).build();
                }).build();
        api = new PushApi(sessions, client, (manager, owner, token) -> {
            throw new AssertionError("Unexpected renewal");
        });
        coordinator = new PushCoordinator(sessions, api, notices, directory);
    }

    private void login(long account) throws Exception {
        AuthSessionManager.Handle handle = sessions.login(sessions.beginLogin(), account, "access", "refresh");
        runner.runOnMainSync(() -> {
            bound = navigation.bind(account, handle);
            coordinator.signedIn(bound, handle);
        });
    }

    private void receive(PushEvent event) {
        coordinator.receive(event);
        runner.waitForIdleSync();
    }

    @After public void cleanUp() throws Exception {
        Files.deleteIfExists(directory.resolve("push-device-id"));
        Files.deleteIfExists(directory);
    }

    @Test public void oneInstallationAcrossTokenChangesLoginsAndProcessRestart() throws Exception {
        coordinator.newToken("early");
        receive(call);
        assertTrue(puts.isEmpty());
        assertEquals(0, reads);
        login(42);
        coordinator.newToken("early");
        coordinator.newToken("early");
        assertEquals(1, puts.size());
        coordinator.newToken("rotated");
        login(43);
        coordinator.newToken("rotated");
        new PushCoordinator(sessions, api, notices, directory).newToken("rotated");
        assertEquals(4, puts.size());
        String id = new String(Files.readAllBytes(directory.resolve("push-device-id")), StandardCharsets.US_ASCII);
        assertEquals(id, UUID.fromString(id).toString());
        for (String path : puts) assertEquals("/api/v1/users/me/devices/" + id, path);
    }

    @Test public void failedRegistrationCanRetryAndOldOwnerCannotOverwrite() throws Exception {
        login(42);
        status = 503;
        coordinator.newToken("device");
        status = 204;
        coordinator.newToken("device");
        coordinator.newToken("device");
        assertEquals(2, puts.size());
        AuthSessionManager.Handle old = sessions.currentHandle();
        login(43);
        new DeviceRegistration(directory, api).sync(old, "stale", () -> false);
        assertEquals(2, puts.size());
    }

    @Test public void coldStartVerifiesRingingAndCancelsWhenAnotherDeviceAccepts() throws Exception {
        sessions.login(sessions.beginLogin(), 42, "access", "refresh");
        receive(call);
        receive(call);
        assertEquals(List.of(call.key()), shown);
        state = "ACCEPTED";
        receive(call);
        assertTrue(shown.isEmpty());
    }

    @Test public void onlyCallsAreConsumedBySocketWithoutAnOpenRoom() throws Exception {
        login(42);
        receive(message);
        receive(call);
        assertEquals(2, shown.size());
        JSONObject accepted = new JSONObject().put("callId", ID);
        JSONObject created = new JSONObject().put("messageId", ID).put("conversationId", "15");
        runner.runOnMainSync(() -> coordinator.realtime(bound, "call.accepted", accepted));
        assertEquals(List.of(message.key()), shown);
        runner.runOnMainSync(() -> coordinator.realtime(bound, "message.created", created));
        assertEquals(List.of(message.key()), shown);
        login(42);
        runner.runOnMainSync(() -> {
            coordinator.realtime(bound, "call.ended", accepted);
            coordinator.realtime(bound, "message.created", created);
        });
        receive(call);
        receive(message);
        assertEquals(List.of(message.key()), shown);
    }

    @Test public void readMarkerCancelsOnlyThisAccountsMatchingRoomAndOlderNotices() throws Exception {
        login(42);
        receive(message);
        receive(call);
        JSONObject reader = new JSONObject().put("conversationId", "15")
                .put("lastReadMessageId", ID).put("userId", "3");
        runner.runOnMainSync(() -> {
            coordinator.realtime(bound, "conversation.read", reader);
            coordinator.messagesRead(bound, 16, Long.parseLong(ID));
            coordinator.messagesRead(bound, 15, Long.parseLong(ID) - 1);
        });
        assertEquals(List.of(message.key(), call.key()), shown);
        reader.put("userId", "42");
        runner.runOnMainSync(() -> coordinator.realtime(bound, "conversation.read", reader));
        assertEquals(List.of(call.key()), shown);
        receive(message);
        assertEquals(List.of(call.key()), shown);
    }

    @Test public void ownReadBeforeDelayedPushDoesNotLeakAcrossLogin() throws Exception {
        login(42);
        SessionManager.Session previous = bound;
        runner.runOnMainSync(() -> {
            coordinator.messagesRead(bound, 15, Long.parseLong(ID));
            coordinator.messagesRead(bound, 15, 1);
        });
        receive(message);
        assertTrue(shown.isEmpty());
        login(42);
        runner.runOnMainSync(() -> coordinator.messagesRead(previous, 15, Long.parseLong(ID)));
        receive(message);
        receive(message);
        assertEquals(List.of(message.key()), shown);
    }

    @Test public void signOutImmediatelyBlocksPushBeforeStorageIsCleared() throws Exception {
        login(42);
        receive(call);
        assertEquals(1, shown.size());
        runner.runOnMainSync(() -> coordinator.signedOut(bound));
        receive(message);
        coordinator.newToken("late");
        assertEquals(1, reads);
        assertTrue(puts.isEmpty());
        assertTrue(shown.isEmpty());
    }

    @Test public void notificationTargetSurvivesRestoreOnlyForItsOwnerAndOnlyOnce() throws Exception {
        Context context = runner.getTargetContext();
        coordinator.tapped(PushEntryActivity.intent(context, message, 42, 60000));
        login(42);
        PushCoordinator.Target waiting = coordinator.peekTarget(bound);
        assertNotNull(waiting);
        assertSame(waiting, coordinator.peekTarget(bound));
        PushCoordinator.Target target = coordinator.takeTarget(bound);
        assertSame(waiting, target);
        assertNotNull(target);
        assertEquals(15, target.conversation);
        assertEquals(Long.parseLong(ID), target.id);
        assertNull(coordinator.takeTarget(bound));
        coordinator.tapped(PushEntryActivity.intent(context, call, 42, 12000));
        assertEquals(0, coordinator.takeTarget(bound).conversation);
        coordinator.tapped(PushEntryActivity.intent(context, call, 43, 12000));
        assertNull(coordinator.takeTarget(bound));
        coordinator.tapped(PushEntryActivity.intent(context, message, 42, -1));
        assertNull(coordinator.takeTarget(bound));
    }

    @Test public void anotherTapReplacesThePendingTargetAndReloginDropsIt() throws Exception {
        Context context = runner.getTargetContext();
        login(42);
        coordinator.tapped(PushEntryActivity.intent(context, message, 42, 60000));
        PushCoordinator.Target old = coordinator.peekTarget(bound);
        coordinator.tapped(PushEntryActivity.intent(context, call, 42, 60000));
        assertNotSame(old, coordinator.peekTarget(bound));
        assertEquals(0, coordinator.peekTarget(bound).conversation);
        login(42);
        assertNull(coordinator.peekTarget(bound));
    }

    @Test public void messageAlertsUpgradeOnlyTheOriginalDefaults() {
        assertTrue(PushNotifications.canUseHeadsUpChannel(null));
        NotificationChannel original = new NotificationChannel("messages", "Messages",
                NotificationManager.IMPORTANCE_DEFAULT);
        assertTrue(PushNotifications.canUseHeadsUpChannel(original));
        original.setShowBadge(false);
        assertFalse(PushNotifications.canUseHeadsUpChannel(original));
        original.setShowBadge(true);
        original.setSound(null, null);
        assertFalse(PushNotifications.canUseHeadsUpChannel(original));
        for (int level : new int[] {NotificationManager.IMPORTANCE_NONE, NotificationManager.IMPORTANCE_LOW,
                NotificationManager.IMPORTANCE_MIN, NotificationManager.IMPORTANCE_HIGH}) {
            assertFalse(PushNotifications.canUseHeadsUpChannel(new NotificationChannel("messages", "Messages", level)));
        }
    }

    @Test public void freshMessageChannelAllowsSoundAndHeadsUp() {
        NotificationChannel channel = PushNotifications.newMessageChannel(runner.getTargetContext());
        assertNotEquals("messages", channel.getId());
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.getImportance());
        assertNotNull(channel.getSound());
    }

    @Test public void notificationTapIsImmutablePrivateAndNeverAnswersTheCall() {
        Context context = runner.getTargetContext();
        PushNotifications ui = new PushNotifications(context);
        Notification ring = ui.build(call, 12000, 42);
        Notification chat = ui.build(message, 60000, 42);
        assertNotEquals(ring.contentIntent, chat.contentIntent);
        assertNotEquals(ring.getChannelId(), chat.getChannelId());
        assertEquals(Notification.VISIBILITY_PRIVATE, ring.visibility);
        assertEquals(Notification.VISIBILITY_PRIVATE, chat.visibility);
        assertTrue(chat.contentIntent.isImmutable());
        assertNull(chat.fullScreenIntent);
        assertTrue((chat.flags & Notification.FLAG_ONLY_ALERT_ONCE) != 0);
        assertEquals(Notification.CATEGORY_CALL, ring.category);
        assertEquals(Notification.CATEGORY_MESSAGE, chat.category);
        assertEquals(12000, ring.getTimeoutAfter());
        assertTrue(ring.contentIntent.isImmutable());
        assertNull(ring.fullScreenIntent);
        assertNull(ring.actions);
    }
}
