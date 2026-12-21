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
import com.example.chatapp.R;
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
    private final PushEvent invite = PushEvent.parse(Map.of("type", "friend.request.created",
            "requestId", ID, "senderId", "3"));
    private volatile boolean invitationWithdrawn;
    private final PushEvent message = PushEvent.parse(Map.of("type", "message.created",
            "messageId", ID, "conversationId", "15"));
    private SessionManager.Session bound;
    private PushCoordinator coordinator;
    private PushApi api;
    private Path directory;
    private int status = 204;
    private int reads;
    private String state = "RINGING";
    private String membership = "INVITED";
    private volatile boolean ownMessage, removed;
    private final java.util.concurrent.CountDownLatch posted = new java.util.concurrent.CountDownLatch(1);

    private final PushCoordinator.Notices notices = new PushCoordinator.Notices() {
        @Override public void requestOnce(Activity activity) { fail("No permission prompt in background"); }
        @Override public void show(PushEvent event, long lifetime, long accountId, JSONObject verified) {
            assertEquals(42, accountId);
            assertTrue(lifetime > 0);
            shown.add(event.key());
            posted.countDown();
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
                    if (path.equals("/api/v1/friend-activity")) {
                        assertEquals("received", chain.request().url().queryParameter("view"));
                        assertEquals("3", chain.request().url().queryParameter("peer"));
                        assertEquals("1", chain.request().url().queryParameter("limit"));
                        String item = invitationWithdrawn ? "" : invitationDetail().toString();
                        return reply.code(200).body(ResponseBody.create("{\"items\":[" + item + "]}", null)).build();
                    }
                    if (path.equals("/api/v1/call-rooms/" + ID)) {
                        return reply.code(200).body(ResponseBody.create(roomDetail().toString(), null)).build();
                    }
                    if (path.equals("/api/v1/messages/" + ID + "/reactions")) {
                        String item = removed ? "" : "{\"userId\":\"3\",\"displayName\":\"Lan\",\"emoji\":\"👍\"}";
                        return reply.code(200).body(ResponseBody.create("{\"items\":[" + item + "],\"hasMore\":false}", null)).build();
                    }
                    String detail = path.equals("/api/v1/calls/" + ID)
                            ? "{\"callId\":\"" + ID + "\",\"callerId\":\"3\",\"calleeId\":\"42\","
                            + "\"status\":\"" + state + "\",\"expiresAt\":\"" + Instant.now().plusSeconds(20) + "\"}"
                            : "{\"messageId\":\"" + ID + "\",\"conversationId\":\"15\","
                            + "\"sender\":{\"userId\":\"" + (ownMessage ? "42" : "3") + "\"},\"createdAt\":\"" + Instant.now() + "\"}";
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

    private JSONObject invitationDetail() {
        try {
            return new JSONObject().put("requestId", Long.parseLong(ID)).put("senderId", 3).put("receiverId", 42)
                    .put("status", "PENDING").put("createdAt", Instant.now().toString())
                    .put("otherUser", new JSONObject().put("userId", 3).put("displayName", "Lan"));
        } catch (org.json.JSONException e) { throw new AssertionError(e); }
    }

    @Test public void invitationUsesOneAlertAndOpensReceivedRequests() throws Exception {
        login(42);
        JSONObject created = new JSONObject().put("requestId", Long.parseLong(ID))
                .put("sender", new JSONObject().put("userId", 3));
        runner.runOnMainSync(() -> coordinator.realtime(bound, "friend.request.created", created));
        assertTrue(posted.await(3, java.util.concurrent.TimeUnit.SECONDS));
        receive(invite);
        assertEquals(List.of(invite.key()), shown);
        coordinator.tapped(PushEntryActivity.intent(runner.getTargetContext(), invite, 42, 60000));
        assertTrue(coordinator.takeTarget(bound).friendRequest);
        runner.runOnMainSync(() -> coordinator.realtime(bound, "friend.request.updated", created));
        receive(invite);
        assertTrue(shown.isEmpty());
    }

    @Test public void coldInvitationRequiresPendingRequestForCurrentAccount() throws Exception {
        sessions.login(sessions.beginLogin(), 42, "access", "refresh");
        PushEvent update = PushEvent.parse(Map.of("type", "friend.request.updated",
                "requestId", ID, "senderId", "3"));
        receive(invite);
        receive(update);
        assertEquals(List.of(invite.key()), shown);
        invitationWithdrawn = true;
        receive(update);
        assertTrue(shown.isEmpty());
        for (JSONObject invalid : List.of(invitationDetail().put("requestId", 9),
                invitationDetail().put("receiverId", 7), invitationDetail().put("senderId", 42),
                invitationDetail().put("otherUser", JSONObject.NULL), invitationDetail().put("status", "CANCELLED"),
                invitationDetail().put("createdAt", Instant.now().minusSeconds(3601).toString()))) {
            assertEquals(0, invite.verifiedLifetime(invalid, 42, Instant.now()));
        }
    }

    @Test public void invitationUsesHighImportanceAndRespectsPreviewPreference() {
        Context app = runner.getTargetContext();
        PushNotifications ui = new PushNotifications(app);
        long account = 42;
        boolean previous = NotificationPreviews.enabled(app, account);
        try {
            NotificationPreviews.setEnabled(app, account, false);
            Notification hidden = ui.build(invite, 60000, account, invitationDetail());
            String generic = app.getString(R.string.group_requests_title);
            assertEquals(generic, hidden.extras.getString(Notification.EXTRA_TEXT));
            assertEquals(NotificationManager.IMPORTANCE_HIGH, app.getSystemService(NotificationManager.class)
                    .getNotificationChannel(hidden.getChannelId()).getImportance());
            assertNotEquals(hidden.contentIntent, ui.build(call, 20000, account, null).contentIntent);
            NotificationPreviews.setEnabled(app, account, true);
            Notification preview = ui.build(invite, 60000, account, invitationDetail());
            assertTrue(preview.extras.getString(Notification.EXTRA_TEXT).contains("Lan"));
            assertEquals(generic, preview.publicVersion.extras.getString(Notification.EXTRA_TEXT));
        } finally {
            NotificationPreviews.setEnabled(app, account, previous);
        }
    }

    private JSONObject roomDetail() {
        try {
            return new JSONObject().put("roomId", ID).put("conversationId", "15").put("callerId", "3")
                    .put("title", "Team").put("media", "VIDEO").put("status", state)
                    .put("membership", membership).put("selected", false).put("createdAt", Instant.now().toString());
        } catch (org.json.JSONException e) { throw new AssertionError(e); }
    }

    @Test public void coldVideoAndVoiceUseSeparateIdsAndDismissOnlyAfterVerification() throws Exception {
        sessions.login(sessions.beginLogin(), 42, "access", "refresh");
        PushEvent video = PushEvent.parse(Map.of("type", "room.incoming", "roomId", ID));
        PushEvent dismiss = PushEvent.parse(Map.of("type", "room.dismissed", "roomId", ID));
        receive(video);
        receive(video);
        receive(call);
        receive(dismiss);
        assertEquals(List.of(video.key(), call.key()), shown);
        membership = "JOINED";
        receive(dismiss);
        assertEquals(List.of(call.key()), shown);
        state = "CANCELLED";
        receive(PushEvent.parse(Map.of("type", "call.dismissed", "callId", ID)));
        assertTrue(shown.isEmpty());
        assertEquals(6, reads);
    }

    @Test public void roomNeedsFreshInvitationAndMatchingPeerAndMedia() throws Exception {
        PushEvent room = PushEvent.parse(Map.of("type", "room.incoming", "roomId", ID));
        Instant now = Instant.now();
        JSONObject detail = roomDetail().put("media", "AUDIO").put("status", "CONNECTED")
                .put("createdAt", now.minusSeconds(12).toString());
        assertEquals(18000, room.verifiedLifetime(detail, 42, now));
        assertEquals(0, room.verifiedLifetime(detail, 3, now));
        assertEquals(0, room.verifiedLifetime(detail, 42, now.plusSeconds(18)));
        assertEquals(0, room.verifiedLifetime(roomDetail().put("selected", true), 42, now));
        assertEquals(0, room.verifiedLifetime(roomDetail().put("membership", "DECLINED"), 42, now));
        assertEquals(0, room.verifiedLifetime(roomDetail().put("roomId", "123"), 42, now));
        assertEquals(0, room.verifiedLifetime(roomDetail().put("status", "ENDED"), 42, now));
        assertNull(PushEvent.parse(Map.of("type", "room.incoming", "roomId", ID, "callId", ID)));
    }

    @Test public void socketFirstRingsOnceAndRoomTapKeepsItsResourceType() throws Exception {
        login(42);
        PushEvent room = PushEvent.parse(Map.of("type", "room.incoming", "roomId", ID));
        runner.runOnMainSync(() -> {
            coordinator.ringing(bound, roomDetail(), true, "");
            coordinator.ringing(bound, roomDetail(), true, "");
        });
        receive(room);
        assertEquals(List.of(room.key()), shown);
        coordinator.tapped(PushEntryActivity.intent(runner.getTargetContext(), room, 42, 20000));
        assertTrue(coordinator.takeTarget(bound).room);
        runner.runOnMainSync(() -> coordinator.roomHandled(bound, room.id));
        receive(room);
        assertTrue(shown.isEmpty());
    }

    @Test public void coldMessagesAndInvitationsArePostedBeforeReturnAndSurviveRestore() throws Exception {
        AuthSessionManager.Handle handle = sessions.login(sessions.beginLogin(), 42, "access", "refresh");
        coordinator.receive(message);
        coordinator.receive(invite);
        assertEquals(List.of(message.key(), invite.key()), shown);
        runner.runOnMainSync(() -> {
            bound = navigation.bind(42, handle);
            coordinator.signedIn(bound, handle);
        });
        receive(message);
        receive(invite);
        assertEquals(List.of(message.key(), invite.key()), shown);
    }

    @Test public void restoreDoesNotClearOrReplayAnAlreadyRingingCall() throws Exception {
        AuthSessionManager.Handle handle = sessions.login(sessions.beginLogin(), 42, "access", "refresh");
        receive(call);
        runner.runOnMainSync(() -> {
            bound = navigation.bind(42, handle);
            coordinator.signedIn(bound, handle);
        });
        assertEquals(List.of(call.key()), shown);
        receive(call);
        assertEquals(List.of(call.key()), shown);
    }

    @Test public void openNeverAnswersAndResponsesRequireSameUnexpiredRoom() throws Exception {
        login(42);
        PushEvent room = PushEvent.parse(Map.of("type", "room.incoming", "roomId", ID));
        android.content.Intent open = PushEntryActivity.intent(runner.getTargetContext(), room, 42, 20000);
        coordinator.tapped(open);
        assertEquals(PushCoordinator.CallAction.OPEN, coordinator.takeTarget(bound).action);
        coordinator.tapped(open.putExtra("response", "ANSWER"));
        PushCoordinator.Target target = coordinator.takeTarget(bound);
        assertEquals(PushCoordinator.CallAction.ANSWER, target.action);
        assertTrue(target.stillRinging(roomDetail()));
        assertFalse(target.stillRinging(roomDetail().put("membership", "JOINED")));
        assertFalse(target.stillRinging(roomDetail().put("roomId", "7")));
        assertFalse(target.stillRinging(roomDetail().put("createdAt", Instant.now().minusSeconds(32).toString())));
    }

    @Test public void isolatedSystemNotification() throws Exception {
        org.junit.Assume.assumeTrue("yes".equals(InstrumentationRegistry.getArguments().getString("isolatedRinging")));
        Context context = runner.getTargetContext();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel("calls", "Calls", NotificationManager.IMPORTANCE_HIGH));
        PushNotifications real = new PushNotifications(context);
        sessions.login(sessions.beginLogin(), 42, "access", "refresh");
        coordinator = new PushCoordinator(sessions, api, real, directory);
        try {
            receive(call);
            long deadline = android.os.SystemClock.elapsedRealtime() + 5000;
            while (android.os.SystemClock.elapsedRealtime() < deadline && java.util.Arrays.stream(manager.getActiveNotifications())
                    .noneMatch(n -> ("chatapp.push." + call.key()).equals(n.getTag()))) android.os.SystemClock.sleep(50);
            var notice = java.util.Arrays.stream(manager.getActiveNotifications())
                    .filter(n -> ("chatapp.push." + call.key()).equals(n.getTag())).findFirst().orElseThrow();
            NotificationChannel channel = manager.getNotificationChannel(notice.getNotification().getChannelId());
            assertEquals(android.provider.Settings.System.DEFAULT_RINGTONE_URI, channel.getSound());
            assertEquals(android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE, channel.getAudioAttributes().getUsage());
            assertTrue((notice.getNotification().flags & Notification.FLAG_INSISTENT) != 0);
            assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.getImportance());
            assertTrue(channel.shouldVibrate());
            assertEquals(Notification.CallStyle.class.getName(),
                    notice.getNotification().extras.getString(Notification.EXTRA_TEMPLATE));
            state = "CANCELLED";
            receive(PushEvent.parse(Map.of("type", "call.dismissed", "callId", ID)));
            deadline = android.os.SystemClock.elapsedRealtime() + 5000;
            while (android.os.SystemClock.elapsedRealtime() < deadline && java.util.Arrays.stream(manager.getActiveNotifications())
                    .anyMatch(n -> ("chatapp.push." + call.key()).equals(n.getTag()))) android.os.SystemClock.sleep(50);
            assertFalse(java.util.Arrays.stream(manager.getActiveNotifications())
                    .anyMatch(n -> ("chatapp.push." + call.key()).equals(n.getTag())));
        } finally { real.cancel(call.key()); }
    }

    @Test public void callsUseRingtoneAndRespectCustomizedOrDisabledChannels() {
        NotificationChannel channel = PushNotifications.newCallChannel(runner.getTargetContext());
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.getImportance());
        assertEquals(android.provider.Settings.System.DEFAULT_RINGTONE_URI, channel.getSound());
        assertEquals(android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE, channel.getAudioAttributes().getUsage());
        assertTrue(channel.shouldVibrate());
        NotificationChannel old = new NotificationChannel("calls", "Calls", NotificationManager.IMPORTANCE_HIGH);
        assertTrue(PushNotifications.canMigrateCalls(old));
        old.setSound(null, null);
        assertFalse(PushNotifications.canMigrateCalls(old));
        assertFalse(PushNotifications.canMigrateCalls(new NotificationChannel("calls", "Calls", 0)));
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

    private PushEvent reaction(String eventId) {
        return PushEvent.parse(Map.of("type", "message.reaction.updated", "messageId", ID,
                "conversationId", "15", "userId", "3", "eventId", eventId));
    }

    @Test public void socketAndPushAlertOnceForReactionOnAnAlreadyReadMessage() throws Exception {
        login(42);
        ownMessage = true;
        String eventId = UUID.randomUUID().toString();
        PushEvent hint = reaction(eventId);
        assertNotNull(hint);
        JSONObject data = new JSONObject().put("messageId", ID).put("conversationId", "15")
                .put("userId", "3").put("emoji", "👍");
        runner.runOnMainSync(() -> {
            coordinator.messagesRead(bound, 15, Long.parseLong(ID));
            coordinator.realtime(bound, "message.reaction.updated", data, eventId);
        });
        assertTrue(posted.await(5, java.util.concurrent.TimeUnit.SECONDS));
        receive(hint);
        assertEquals(List.of(hint.key()), shown);
        runner.runOnMainSync(() -> coordinator.roomOpened(bound, 15));
        assertTrue(shown.isEmpty());
        receive(hint);
        assertTrue(shown.isEmpty());
    }

    @Test public void reactionsRequireAnExistingReactionOnMyMessageByAnotherUser() throws Exception {
        login(42);
        assertNull(reaction("invalid"));
        receive(reaction(UUID.randomUUID().toString()));
        ownMessage = true;
        removed = true;
        receive(reaction(UUID.randomUUID().toString()));
        removed = false;
        receive(PushEvent.reaction(UUID.randomUUID().toString(), 15, Long.parseLong(ID), 42));
        assertTrue(shown.isEmpty());
        PushEvent hint = reaction(UUID.randomUUID().toString());
        receive(hint);
        assertEquals(List.of(hint.key()), shown);
        JSONObject remove = new JSONObject().put("messageId", ID).put("conversationId", "15")
                .put("userId", "3").put("emoji", JSONObject.NULL);
        runner.runOnMainSync(() -> coordinator.realtime(bound, "message.reaction.updated", remove, UUID.randomUUID().toString()));
        assertTrue(shown.isEmpty());
    }

    @Test public void previewsAreOptInPerAccountAndHaveARedactedPublicVersion() throws Exception {
        Context context = runner.getTargetContext();
        long account = Long.MAX_VALUE - 123;
        PushNotifications ui = new PushNotifications(context);
        JSONObject detail = new JSONObject().put("sender", new JSONObject().put("displayName", "Lan"))
                .put("type", "TEXT").put("text", "Xin\nchào");
        JSONObject actor = new JSONObject().put("displayName", "Lan").put("emoji", "👍");
        PushEvent hint = reaction(UUID.randomUUID().toString());
        String generic = context.getString(R.string.core_push_message);
        try {
            assertFalse(NotificationPreviews.enabled(context, account));
            assertEquals(generic, ui.build(message, 60000, account, detail).extras.getString(Notification.EXTRA_TEXT));
            NotificationPreviews.setEnabled(context, account, true);
            Notification text = ui.build(message, 60000, account, detail);
            assertEquals("Lan", text.extras.getString(Notification.EXTRA_TITLE));
            assertEquals("Xin chào", text.extras.getString(Notification.EXTRA_TEXT));
            assertEquals(generic, text.publicVersion.extras.getString(Notification.EXTRA_TEXT));
            assertEquals(generic, ui.build(message, 60000, account - 1, detail).extras.getString(Notification.EXTRA_TEXT));
            Notification emoji = ui.build(hint, 60000, account, actor);
            assertEquals("Lan", emoji.extras.getString(Notification.EXTRA_TITLE));
            assertTrue(emoji.extras.getString(Notification.EXTRA_TEXT).contains("👍"));
            assertNotEquals(emoji.contentIntent, text.contentIntent);
            assertEquals(context.getString(R.string.core_push_reaction),
                    emoji.publicVersion.extras.getString(Notification.EXTRA_TEXT));
            detail.put("text", JSONObject.NULL).put("type", "VOICE");
            assertEquals(context.getString(R.string.chat_voice_message),
                    ui.build(message, 60000, account, detail).extras.getString(Notification.EXTRA_TEXT));
        } finally {
            NotificationPreviews.setEnabled(context, account, false);
        }
        assertEquals(context.getString(R.string.core_push_reaction),
                ui.build(hint, 60000, account, actor).extras.getString(Notification.EXTRA_TEXT));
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
        assertTrue((ring.flags & Notification.FLAG_INSISTENT) != 0);
        assertEquals(0, chat.flags & Notification.FLAG_INSISTENT);
        assertTrue(ring.contentIntent.isImmutable());
        assertEquals(ring.contentIntent, ring.fullScreenIntent);
        assertEquals(Notification.CallStyle.class.getName(), ring.extras.getString(Notification.EXTRA_TEMPLATE));
        assertEquals(2, ring.actions.length);
        assertNotEquals(ring.contentIntent, ring.actions[0].actionIntent);
        assertNotEquals(ring.actions[0].actionIntent, ring.actions[1].actionIntent);
        for (Notification.Action action : ring.actions) assertTrue(action.actionIntent.isImmutable());
    }
}
