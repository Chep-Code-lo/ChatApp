package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.Manifest;
import android.app.Instrumentation;
import android.app.Notification;
import android.app.NotificationManager;
import android.app.UiAutomation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.AudioManager;
import android.media.AudioDeviceInfo;
import android.os.SystemClock;
import android.view.View;
import android.view.inspector.WindowInspector;
import android.widget.TextView;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import com.example.chatapp.group.GroupConversationActivity;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import okhttp3.OkHttpClient;
import okhttp3.Call;
import okhttp3.MultipartBody;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.webrtc.PeerConnection.IceServer;

@RunWith(AndroidJUnit4.class)
public class ChatVoiceRotationTest {
    private static final Pattern CLOCK = Pattern.compile("(\\d+):(\\d{2})");
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final Context context = new ContextWrapper(runner.getTargetContext().getApplicationContext()) {
        @Override public void startActivity(Intent intent) {} // Launch only the conversation.
    };
    private Set<File> existing;
    private final CountDownLatch uploading = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final List<String> attempts = new CopyOnWriteArrayList<>();
    private final List<String> callActions = new CopyOnWriteArrayList<>();
    private final List<String> outgoingIds = new CopyOnWriteArrayList<>();
    private volatile String remoteStatus = "RINGING";
    private final UUID loginId = UUID.randomUUID();
    private final String token = ChatRealtimeConnectionTest.jwt(2, loginId, "access",
            java.time.Instant.now().getEpochSecond() + 600);
    private volatile UUID winner = loginId;
    private volatile ChatRealtimeConnectionTest.Socket socket;
    private final AtomicInteger uploads = new AtomicInteger();
    private volatile boolean lostAccept, holdReconnect;
    private volatile byte[] recordedAudio;
    private final List<String> downloads = new CopyOnWriteArrayList<>();
    private final AtomicInteger callDetails = new AtomicInteger();
    private volatile boolean callsOffline;
    private final AtomicInteger iceRequests = new AtomicInteger();
    private final CountDownLatch releaseIce = new CountDownLatch(1);
    private final CountDownLatch ended = new CountDownLatch(1);
    private final CountDownLatch created = new CountDownLatch(1);
    private final CountDownLatch releaseStart = new CountDownLatch(1);
    private final CountDownLatch cancelled = new CountDownLatch(1);
    private volatile boolean successfulStart;
    private volatile String expiresAt;
    private volatile boolean holdIce, unavailableIce, iceTimeout;
    private volatile Call iceCall;
    private boolean groupRoom;

    @Before public void setup() {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            runner.getUiAutomation().grantRuntimePermission(context.getPackageName(), Manifest.permission.RECORD_AUDIO);
        }
        existing = recordings();
        login(List.of());
    }

    private void login(List<IceServer> servers) {
        OkHttpClient offline = new OkHttpClient.Builder().followRedirects(false)
                .dns(host -> { throw new AssertionError("Unexpected network call"); })
                .addInterceptor(chain -> respond(chain.call(), chain.request())).build();
        runner.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"),
                2, () -> token, servers, offline, (request, listener) -> {
                    assertEquals("/ws", request.url().encodedPath());
                    socket = new ChatRealtimeConnectionTest.Socket(request, listener);
                    if (!holdReconnect) listener.onOpen(socket, socket.response(101));
                    return socket;
                }));
    }

    @After public void cleanup() {
        releaseStart.countDown();
        releaseIce.countDown();
        release.countDown();
        runner.runOnMainSync(ChatActivity::clearSession);
    }

    @Test public void recordingContinuesAcrossRecreationAndReviewKeepsTheSameFileUntilCancelled() {
        UiAutomation device = runner.getUiAutomation();
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            File draft = startRecording(screen);
            int orientation = context.getResources().getConfiguration().orientation;
            int[] rotation = new int[1];
            screen.onActivity(host -> rotation[0] = host.getDisplay().getRotation());
            assertTrue(device.setRotation((rotation[0] + 1) % 4));
            await(screen, "rotated recorder", host ->
                    host.getResources().getConfiguration().orientation != orientation && recordingSeconds(host) >= 0);
            int[] restored = new int[1];
            screen.onActivity(host -> restored[0] = recordingSeconds(host));
            assertTrue("Recording clock restarted at zero", restored[0] >= 1);
            await(screen, "recording clock after recreation", host -> recordingSeconds(host) > restored[0]);
            assertEquals(Set.of(draft), newRecordings());
            screen.onActivity(host -> {
                View dialog = dialogWithButton(host, R.string.chat_voice_stop);
                assertNotNull(dialog);
                assertTrue(dialog.findViewById(android.R.id.button1).performClick());
            });
            await(screen, "review", host -> review(host) != null);
            long size = draft.length();
            assertTrue(size > 0);
            screen.onActivity(host -> assertTrue(review(host).findViewById(android.R.id.button3).performClick()));
            await(screen, "preview playing", ChatVoiceRotationTest::playing);
            screen.recreate();
            await(screen, "restored review", host -> review(host) != null && !playing(host));
            assertEquals(Set.of(draft), newRecordings());
            assertEquals(size, draft.length());
            screen.onActivity(host -> assertTrue(review(host).findViewById(android.R.id.button2).performClick()));
            await(screen, "discarded recording", host -> review(host) == null && !draft.exists());
            assertTrue(newRecordings().isEmpty());
        } finally {
            device.setRotation(UiAutomation.ROTATION_UNFREEZE);
        }
    }

    @Test public void leavingWhileRecordingDiscardsTheFileAndReleasesTheMicrophone() {
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            File first = startRecording(screen);
            screen.moveToState(Lifecycle.State.CREATED);
            assertFalse(first.exists());
            screen.moveToState(Lifecycle.State.RESUMED);
            screen.onActivity(host -> assertEquals(-1, recordingSeconds(host)));
            startRecording(screen);
        }
        assertTrue(newRecordings().isEmpty());
    }

    @Test public void rejectingIncomingCallKeepsRecordingAndReview() {
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            File draft = startRecording(screen);
            incomingCall(screen);
            screen.onActivity(host -> {
                VoiceDraft active = new ViewModelProvider(host).get(VoiceDraftModel.class).draft();
                assertNotNull(active);
                assertEquals(draft, active.file);
                assertTrue(active.recording());
            });
            rejectCall(screen);
            await(screen, "still recording", host -> recordingSeconds(host) >= 1);
            screen.onActivity(host -> dialogWithButton(host, R.string.chat_voice_stop)
                    .findViewById(android.R.id.button1).performClick());
            await(screen, "review", host -> review(host) != null);
            long length = draft.length();
            assertTrue(length > 0);
            incomingCall(screen);
            rejectCall(screen);
            await(screen, "restored review", host -> review(host) != null);
            assertEquals(Set.of(draft), newRecordings());
            assertEquals(length, draft.length());
            assertEquals(List.of("REJECT", "REJECT"), callActions);
            assertEquals(0, iceRequests.get());
            assertTrue(attempts.isEmpty());
        }
        assertTrue(newRecordings().isEmpty());
    }

    @Test public void failedRejectionAndOfflineRefreshRestoreRecorderControls() {
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            File draft = startRecording(screen);
            incomingCall(screen);
            callsOffline = true;
            rejectCall(screen);
            await(screen, "recorder after failed rejection", host -> recordingSeconds(host) >= 1);
            assertEquals(Set.of(draft), newRecordings());
            assertEquals(List.of("REJECT"), callActions);
        }
    }

    @Test public void acceptingCallReleasesMicAndRestoresReviewAfterHangup() {
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            File draft = startRecording(screen);
            incomingCall(screen);
            screen.onActivity(host -> incomingDialog().findViewById(R.id.rtcAcceptButton).performClick());
            await(screen, "accepted call with WebRTC audio", host -> endCallDialog(host) != null
                    && host.getSystemService(AudioManager.class).getMode() == AudioManager.MODE_IN_COMMUNICATION);
            assertEquals(1, iceRequests.get());
            screen.onActivity(host -> {
                VoiceDraft saved = new ViewModelProvider(host).get(VoiceDraftModel.class).draft();
                assertNotNull(saved);
                assertFalse(saved.recording());
                assertEquals(draft, saved.file);
                assertTrue(saved.file.length() > 0);
                assertTrue(review(host) == null);
                endCallDialog(host).findViewById(R.id.rtcEndButton).performClick();
            });
            await(screen, "draft after call", host -> !host.calls.isActive() && review(host) != null);
            assertEquals(List.of("ACCEPT", "END"), callActions);
            assertEquals(Set.of(draft), newRecordings());
            assertTrue(attempts.isEmpty());
        }
        assertTrue(newRecordings().isEmpty());
    }

    @Test public void endWhileWaitingForIceCancelsRequestAndRestoresReview() {
        holdIce = true;
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            File draft = startRecording(screen);
            incomingCall(screen);
            acceptCall(screen);
            screen.onActivity(host -> endCallDialog(host).findViewById(R.id.rtcEndButton).performClick());
            await(screen, "hangup while ICE pending", host -> review(host) != null && !host.calls.isActive());
            assertTrue(iceCall.isCanceled());
            releaseIce.countDown();
            assertTrue(draft.exists());
            assertEquals(1, iceRequests.get());
            assertEquals(List.of("ACCEPT", "END"), callActions);
        }
    }

    @Test public void recreationWhileRingingAndWaitingForIceNeverAcceptsOrStartsTwice() {
        holdIce = true;
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            incomingCall(screen);
            screen.recreate();
            await(screen, "restored ring", host -> incomingDialog() != null);
            assertTrue(callActions.isEmpty());
            acceptCall(screen);
            Call pending = iceCall;
            screen.recreate();
            await(screen, "restored ICE wait", host -> endCallDialog(host) != null);
            screen.onActivity(host -> {
                View dialog = endCallDialog(host);
                assertFalse(dialog.findViewById(R.id.mediaCallMicButton).isEnabled());
                assertFalse(dialog.findViewById(R.id.mediaCallSpeakerButton).isEnabled());
            });
            assertSame(pending, iceCall);
            assertFalse(pending.isCanceled());
            assertEquals(List.of("ACCEPT"), callActions);
            releaseIce.countDown();
            await(screen, "audio ready after recreation", ChatVoiceRotationTest::audioReady);
            assertEquals(1, iceRequests.get());
            screen.onActivity(host -> endCallDialog(host).findViewById(R.id.rtcEndButton).performClick());
            await(screen, "ended once", host -> !host.calls.isActive());
            assertEquals(List.of("ACCEPT", "END"), callActions);
        }
    }

    private static boolean audioReady(ChatConversationActivity host) {
        View dialog = endCallDialog(host);
        return dialog != null && dialog.findViewById(R.id.mediaCallMicButton).isEnabled();
    }

    @Test public void microphoneDenialExplainsRetryAndOffersSettingsOnlyWhenBlocked() {
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            screen.onActivity(host -> host.explainMicrophone(true));
            await(screen, "permission explanation", host -> messageVisible(host.getString(R.string.chat_voice_permission)));
            screen.onActivity(host -> {
                assertTrue(dialogWithButton(host, R.string.media_open_settings) == null);
                for (View window : WindowInspector.getGlobalWindowViews()) {
                    TextView button = window.findViewById(android.R.id.button2);
                    if (button != null && button.isShown() && host.getString(R.string.media_cancel).contentEquals(button.getText())) {
                        button.performClick();
                        return;
                    }
                }
                fail("No dismiss button");
            });
            await(screen, "permission prompt dismissed", host -> !messageVisible(host.getString(R.string.chat_voice_permission)));
            screen.onActivity(host -> host.explainMicrophone(false));
            await(screen, "blocked permission", host -> dialogWithButton(host, R.string.media_open_settings) != null);
            assertTrue(callActions.isEmpty());
            assertTrue(newRecordings().isEmpty());
        }
    }

    @Test public void groupThreadReceivesPersonalCallOverWsAndMergesVerifiedPush() {
        groupRoom = true;
        Intent room = new Intent(context, GroupConversationActivity.class).putExtra("chat_id", "17");
        try (ActivityScenario<ChatConversationActivity> screen = ActivityScenario.launch(room)) {
            await(screen, "group socket", host -> socket != null && host.findViewById(R.id.chatMessagesList) != null);
            event("call.incoming");
            await(screen, "incoming in group", host -> incomingDialog() != null);
            screen.onActivity(host -> assertTrue(ChatActivity.onVerifiedPush(host.session.source, 29, 0)));
            await(screen, "push reverified", host -> callDetails.get() >= 2);
            rejectCall(screen);
            assertEquals(List.of("REJECT"), callActions);
            assertTrue(outgoingIds.isEmpty());
        }
    }

    private void event(String type) {
        ChatRealtimeConnectionTest.Socket active = socket;
        active.listener.onMessage(active, "{\"eventId\":\"" + UUID.randomUUID() + "\",\"type\":\"" + type
                + "\",\"data\":{\"callId\":\"29\"}}");
    }

    private Notification ongoing() {
        for (android.service.notification.StatusBarNotification item :
                context.getSystemService(NotificationManager.class).getActiveNotifications()) {
            if ("ongoing_voice".equals(item.getNotification().getChannelId())) return item.getNotification();
        }
        return null;
    }

    private void allowCallNotice() {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            runner.getUiAutomation().grantRuntimePermission(context.getPackageName(), Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    private void awaitServiceStopped() {
        long limit = SystemClock.uptimeMillis() + 10_000;
        while (SystemClock.uptimeMillis() < limit && (!socket.cancelled || ongoing() != null)) {
            SystemClock.sleep(50);
        }
        assertTrue("Background socket still open", socket.cancelled);
        assertTrue("Call notification still visible", ongoing() == null);
    }

    @Test public void backgroundKeepsPeerAndMuteAndNotificationEndsCallOnce() throws Exception {
        allowCallNotice();
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            incomingCall(screen);
            acceptCall(screen);
            await(screen, "foreground audio", host -> audioReady(host) && ongoing() != null);
            screen.onActivity(host -> endCallDialog(host).findViewById(R.id.mediaCallMicButton).performClick());
            ChatRealtimeConnectionTest.Socket original = socket;
            screen.moveToState(Lifecycle.State.CREATED);
            assertFalse(original.cancelled);
            screen.moveToState(Lifecycle.State.RESUMED);
            await(screen, "restored mute", host -> audioReady(host)
                    && endCallDialog(host).findViewById(R.id.mediaCallMicButton).isSelected());
            assertSame(original, socket);
            assertEquals(1, iceRequests.get());
            screen.moveToState(Lifecycle.State.CREATED);
            Notification notice = ongoing();
            assertNotNull(notice);
            assertTrue((notice.flags & Notification.FLAG_FOREGROUND_SERVICE) != 0);
            assertTrue(notice.contentIntent.isImmutable());
            assertEquals(1, notice.actions.length);
            notice.actions[0].actionIntent.send();
            assertTrue(ended.await(10, TimeUnit.SECONDS));
            awaitServiceStopped();
            assertEquals(List.of("ACCEPT", "END"), callActions);
            screen.moveToState(Lifecycle.State.RESUMED);
            screen.onActivity(host -> assertFalse(host.calls.isActive()));
        }
    }

    @Test public void backgroundLogoutReleasesServiceAndInvalidatesNotificationActions() {
        allowCallNotice();
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            incomingCall(screen);
            acceptCall(screen);
            await(screen, "foreground audio", host -> audioReady(host) && ongoing() != null);
            Notification original = ongoing();
            assertNotNull(original);
            screen.moveToState(Lifecycle.State.CREATED);
            runner.runOnMainSync(ChatActivity::clearSession);
            awaitServiceStopped();
            runner.waitForIdleSync();
            for (android.app.PendingIntent action : List.of(original.contentIntent, original.actions[0].actionIntent)) {
                try {
                    action.send();
                    fail("Old call notification still usable after logout");
                } catch (android.app.PendingIntent.CanceledException expected) {
                    // Neither action may be delivered to the next session.
                }
            }
            assertEquals(List.of("ACCEPT"), callActions);
        }
    }

    @Test public void remoteEndWhileBackgroundedReleasesServiceWithoutSecondEnd() {
        allowCallNotice();
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            incomingCall(screen);
            acceptCall(screen);
            await(screen, "foreground audio", host -> audioReady(host) && ongoing() != null);
            screen.moveToState(Lifecycle.State.CREATED);
            remoteStatus = "ENDED";
            event("call.ended");
            awaitServiceStopped();
            assertEquals(List.of("ACCEPT"), callActions);
            screen.moveToState(Lifecycle.State.RESUMED);
            screen.onActivity(host -> assertFalse(host.calls.isActive()));
        }
    }

    @Test public void rotatingLivePeerKeepsMuteAndEndRestoresAudioMode() {
        UiAutomation device = runner.getUiAutomation();
        AudioManager audio = context.getSystemService(AudioManager.class);
        int previous = audio.getMode();
        boolean systemMute = audio.isMicrophoneMute();
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            incomingCall(screen);
            acceptCall(screen);
            await(screen, "WebRTC track", ChatVoiceRotationTest::audioReady);
            int orientation = context.getResources().getConfiguration().orientation;
            int[] rotation = new int[1];
            ChatCallController[] before = new ChatCallController[1];
            screen.onActivity(host -> {
                before[0] = host.calls;
                rotation[0] = host.getDisplay().getRotation();
                View button = endCallDialog(host).findViewById(R.id.mediaCallMicButton);
                assertFalse(button.isSelected());
                assertTrue(button.performClick());
                assertTrue(button.isSelected());
            });
            assertEquals(systemMute, audio.isMicrophoneMute());
            assertTrue(device.setRotation((rotation[0] + 1) % 4));
            await(screen, "rotated muted call", host ->
                    host.getResources().getConfiguration().orientation != orientation && audioReady(host));
            assertEquals(List.of("ACCEPT"), callActions);
            assertEquals(1, iceRequests.get());
            assertEquals(AudioManager.MODE_IN_COMMUNICATION, audio.getMode());
            screen.onActivity(host -> {
                assertSame(before[0], host.calls);
                View dialog = endCallDialog(host);
                View mic = dialog.findViewById(R.id.mediaCallMicButton);
                assertTrue(mic.isSelected());
                assertEquals(host.getString(R.string.media_mic_off), mic.getContentDescription().toString());
                mic.performClick();
                assertFalse(mic.isSelected());
                assertEquals(host.getString(R.string.media_mic_on), mic.getContentDescription().toString());
                dialog.findViewById(R.id.rtcEndButton).performClick();
            });
            await(screen, "audio released", host -> !host.calls.isActive() && audio.getMode() == previous);
            assertEquals(List.of("ACCEPT", "END"), callActions);
            assertEquals(systemMute, audio.isMicrophoneMute());
        } finally {
            device.setRotation(UiAutomation.ROTATION_UNFREEZE);
        }
    }

    @Test public void speakerFollowsAvailableCommunicationDevicesAndSurvivesRecreation() {
        AudioManager audio = context.getSystemService(AudioManager.class);
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            incomingCall(screen);
            acceptCall(screen);
            await(screen, "audio for route change", ChatVoiceRotationTest::audioReady);
            AudioDeviceInfo current = audio.getCommunicationDevice();
            boolean speaker = current != null && current.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER;
            boolean canSwitch = current != null && audio.getAvailableCommunicationDevices().stream()
                    .anyMatch(device -> (device.getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) != speaker);
            screen.onActivity(host -> {
                View control = endCallDialog(host).findViewById(R.id.mediaCallSpeakerButton);
                assertEquals(canSwitch, control.isEnabled());
                if (canSwitch) assertTrue(control.performClick());
            });
            if (canSwitch) {
                await(screen, "switched route", host -> audio.getCommunicationDevice() != null
                        && (audio.getCommunicationDevice().getType() == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) != speaker
                        && endCallDialog(host).findViewById(R.id.mediaCallSpeakerButton).isSelected() != speaker);
            }
            screen.recreate();
            await(screen, "audio controls retained", ChatVoiceRotationTest::audioReady);
            screen.onActivity(host -> {
                View dialog = endCallDialog(host);
                assertEquals(canSwitch != speaker, dialog.findViewById(R.id.mediaCallSpeakerButton).isSelected());
                dialog.findViewById(R.id.rtcEndButton).performClick();
            });
            await(screen, "speaker released", host -> !host.calls.isActive());
            assertEquals(1, iceRequests.get());
            assertEquals(List.of("ACCEPT", "END"), callActions);
        }
    }

    @Test public void acceptanceOnAnotherDeviceKeepsThisDevicesMicrophoneOutOfTheCall() {
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            File draft = startRecording(screen);
            incomingCall(screen);
            remoteStatus = "ACCEPTED";
            screen.onActivity(host -> host.calls.changed(29));
            await(screen, "other session accepted", host -> !host.calls.isActive() && recordingSeconds(host) >= 1);
            assertTrue(draft.exists());
            assertEquals(0, iceRequests.get());
            assertTrue(callActions.isEmpty());
        }
    }

    @Test public void anotherSessionWinningAcceptRaceNeverOpensMicrophone() {
        winner = UUID.randomUUID();
        lostAccept = true;
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            incomingCall(screen);
            screen.onActivity(host -> incomingDialog().findViewById(R.id.rtcAcceptButton).performClick());
            await(screen, "winner verified", host -> !host.calls.isActive());
            assertEquals(List.of("ACCEPT"), callActions);
            assertEquals(2, callDetails.get());
            assertEquals(0, iceRequests.get());
        }
    }

    @Test public void leavingOutgoingRingingCancelsOnceButRotationDoesNot() throws Exception {
        successfulStart = true;
        releaseStart.countDown();
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            await(screen, "peer resolved", host -> host.findViewById(R.id.chatCallButton).isEnabled());
            screen.onActivity(host -> host.findViewById(R.id.chatCallButton).performClick());
            await(screen, "ringing", host -> outgoingVisible(host));
            screen.recreate();
            await(screen, "restored ringing", host -> outgoingVisible(host));
            assertTrue(callActions.isEmpty());
        }
        assertTrue(cancelled.await(10, TimeUnit.SECONDS));
        assertEquals(1, outgoingIds.size());
        assertEquals(List.of("CANCEL"), callActions);
    }

    @Test public void lateStartAfterExitDoesNotLeaveTheOtherDeviceRinging() throws Exception {
        successfulStart = true;
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            await(screen, "peer resolved", host -> host.findViewById(R.id.chatCallButton).isEnabled());
            screen.onActivity(host -> host.findViewById(R.id.chatCallButton).performClick());
            assertTrue(created.await(10, TimeUnit.SECONDS));
        }
        releaseStart.countDown();
        assertTrue(cancelled.await(10, TimeUnit.SECONDS));
        assertEquals(List.of("CANCEL"), callActions);
        assertEquals(0, iceRequests.get());
    }

    @Test public void missedWithoutSocketEventChecksServerAtRingingDeadline() {
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            expiresAt = java.time.Instant.now().plusSeconds(2).toString();
            incomingCall(screen);
            remoteStatus = "MISSED";
            await(screen, "missed call cleared", host -> !host.calls.isActive());
            assertTrue(callDetails.get() >= 2);
            assertTrue(callActions.isEmpty());
            assertEquals(0, iceRequests.get());
        }
    }

    @Test public void outgoingRetryKeepsUuidAndRemoteHangupCancelsSingleIceRequest() {
        holdIce = true;
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            await(screen, "peer resolved", host -> host.findViewById(R.id.chatCallButton).isEnabled());
            screen.onActivity(host -> host.findViewById(R.id.chatCallButton).performClick());
            await(screen, "first start failed", host -> outgoingIds.size() == 1 && !host.calls.isActive());
            screen.onActivity(host -> host.findViewById(R.id.chatCallButton).performClick());
            await(screen, "retry ringing", host -> outgoingIds.size() == 2 && host.calls.isActive()
                    && outgoingVisible(host));
            assertEquals(outgoingIds.get(0), UUID.fromString(outgoingIds.get(1)).toString());
            assertEquals(0, iceRequests.get());
            remoteStatus = "ACCEPTED";
            screen.onActivity(host -> {
                host.calls.changed(29);
                host.calls.changed(29);
            });
            await(screen, "one ICE setup after duplicate accept", host -> callDetails.get() == 3 && iceCall != null);
            remoteStatus = "ENDED";
            screen.onActivity(host -> host.calls.changed(29));
            await(screen, "remote hangup", host -> !host.calls.isActive());
            assertTrue(iceCall.isCanceled());
            assertEquals(1, iceRequests.get());
            assertTrue(callActions.isEmpty());
        }
    }

    @Test public void reconnectChecksSelectionAndFlushesUnsentOfferOnlyOnce() throws Exception {
        holdIce = true;
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            await(screen, "peer resolved", host -> host.findViewById(R.id.chatCallButton).isEnabled());
            screen.onActivity(host -> host.findViewById(R.id.chatCallButton).performClick());
            await(screen, "lost start response", host -> outgoingIds.size() == 1 && !host.calls.isActive());
            screen.onActivity(host -> host.findViewById(R.id.chatCallButton).performClick());
            await(screen, "outgoing", host -> outgoingVisible(host));
            remoteStatus = "ACCEPTED";
            screen.onActivity(host -> host.calls.changed(29));
            await(screen, "ICE pending", host -> iceCall != null);
            ChatRealtimeConnectionTest.Socket first = socket;
            holdReconnect = true;
            first.listener.onFailure(first, new IOException("handover"), null);
            await(screen, "socket disconnected", host -> first.cancelled);
            releaseIce.countDown();
            await(screen, "peer open offline", ChatVoiceRotationTest::audioReady);
            await(screen, "waiting for new handshake", host -> socket != first);
            ChatRealtimeConnectionTest.Socket replacement = socket;
            assertTrue(first.sent.isEmpty());
            assertTrue(replacement.sent.isEmpty());
            int before = callDetails.get();
            replacement.listener.onOpen(replacement, replacement.response(101));
            await(screen, "one offer after REST verification", host -> callDetails.get() > before
                    && replacement.sent.stream().anyMatch(frame -> frame.contains("call.offer")));
            screen.recreate();
            await(screen, "same live peer", ChatVoiceRotationTest::audioReady);
            screen.onActivity(host -> {
                assertEquals(1, replacement.sent.stream().filter(frame -> frame.contains("call.offer")).count());
                endCallDialog(host).findViewById(R.id.rtcEndButton).performClick();
            });
            await(screen, "ended after reconnect", host -> !host.calls.isActive());
            assertEquals(1, iceRequests.get());
            assertEquals(List.of("END"), callActions);
        }
    }

    private static boolean outgoingVisible(Context host) {
        for (View window : WindowInspector.getGlobalWindowViews()) {
            TextView state = window.findViewById(R.id.rtcState);
            View end = window.findViewById(R.id.rtcEndButton);
            if (state != null && state.isShown() && end != null && end.isShown()
                    && host.getString(R.string.chat_call_outgoing).contentEquals(state.getText())) return true;
        }
        return false;
    }

    private static boolean messageVisible(String text) {
        for (View window : WindowInspector.getGlobalWindowViews()) {
            TextView message = window.findViewById(android.R.id.message);
            if (message != null && message.isShown() && text.contentEquals(message.getText())) return true;
        }
        return false;
    }

    @Test public void failedIceDoesNotOpenMediaAndAnotherCallFetchesAgain() {
        unavailableIce = true;
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            for (int attempt = 1; attempt <= 2; attempt++) {
                incomingCall(screen);
                screen.onActivity(host -> incomingDialog().findViewById(R.id.rtcAcceptButton).performClick());
                await(screen, "failed ICE setup", host -> !host.calls.isActive());
                assertEquals(attempt, iceRequests.get());
            }
            assertEquals(List.of("ACCEPT", "ACCEPT"), callActions);
            assertEquals(List.of(ChatCallEvents.mediaState(29, false), ChatCallEvents.mediaState(29, false)), socket.sent);
        }
    }

    @Test public void leavingRoomDuringIceRequestCancelsItAndEndsAcceptedCall() throws Exception {
        holdIce = true;
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            incomingCall(screen);
            acceptCall(screen);
            screen.moveToState(Lifecycle.State.CREATED);
            assertTrue(iceCall.isCanceled());
            assertTrue(ended.await(10, TimeUnit.SECONDS));
            releaseIce.countDown();
            screen.moveToState(Lifecycle.State.RESUMED);
            screen.onActivity(host -> assertFalse(host.calls.isActive()));
            assertEquals(List.of("ACCEPT", "END"), callActions);
        }
    }

    @Test public void expiredInjectedTurnIsReplacedAndLogoutCancelsTheNewRequest() {
        IceServer expired = IceServer.builder("turn:127.0.0.1:3478?transport=udp")
                .setUsername("100:2").setPassword("fixture").createIceServer();
        login(List.of(expired));
        holdIce = true;
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            incomingCall(screen);
            acceptCall(screen);
            runner.runOnMainSync(ChatActivity::clearSession);
            assertTrue(iceCall.isCanceled());
            releaseIce.countDown();
            runner.waitForIdleSync();
            assertEquals(List.of("ACCEPT"), callActions);
            assertEquals(1, iceRequests.get());
        }
    }

    @Test public void validInjectedIceCanOpenMediaWithoutASecondRequest() {
        login(List.of(IceServer.builder("stun:127.0.0.1:3478").createIceServer()));
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            incomingCall(screen);
            screen.onActivity(host -> incomingDialog().findViewById(R.id.rtcAcceptButton).performClick());
            await(screen, "injected ICE", host -> endCallDialog(host) != null
                    && host.getSystemService(AudioManager.class).getMode() == AudioManager.MODE_IN_COMMUNICATION);
            screen.onActivity(host -> endCallDialog(host).findViewById(R.id.rtcEndButton).performClick());
            await(screen, "call ended", host -> !host.calls.isActive());
            assertEquals(0, iceRequests.get());
            assertEquals(List.of("ACCEPT", "END"), callActions);
        }
    }

    @Test public void iceTimeoutReleasesConnectingDialogAndRestoresVoiceDraft() {
        iceTimeout = true;
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            File draft = startRecording(screen);
            incomingCall(screen);
            screen.onActivity(host -> incomingDialog().findViewById(R.id.rtcAcceptButton).performClick());
            await(screen, "draft after ICE timeout", host -> !host.calls.isActive() && review(host) != null);
            assertTrue(draft.exists());
            assertEquals(List.of("ACCEPT"), callActions);
            assertEquals(List.of(ChatCallEvents.mediaState(29, false)), socket.sent);
            assertEquals(1, iceRequests.get());
        }
    }

    private void acceptCall(ActivityScenario<ChatConversationActivity> screen) {
        assertEquals(0, iceRequests.get());
        screen.onActivity(host -> incomingDialog().findViewById(R.id.rtcAcceptButton).performClick());
        await(screen, "ICE request after acceptance", host -> iceCall != null && endCallDialog(host) != null);
    }

    @Test public void transcriptJoinsSegmentsAndReopensWithoutDownloadingAgain() throws Exception {
        var worker = java.util.concurrent.Executors.newSingleThreadExecutor();
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            File draft = startRecording(screen);
            screen.onActivity(host -> dialogWithButton(host, R.string.chat_voice_stop)
                    .findViewById(android.R.id.button1).performClick());
            await(screen, "voice review", host -> review(host) != null);
            recordedAudio = java.nio.file.Files.readAllBytes(draft.toPath());
            screen.onActivity(host -> review(host).findViewById(android.R.id.button2).performClick());
            await(screen, "discard", host -> !draft.exists());
            class TestEngine implements VoiceTranscript.Engine {
                android.speech.RecognitionListener listener;
                boolean released;
                @Override public boolean available() { return true; }
                @Override public void start(Intent intent, android.speech.RecognitionListener listener) {
                    android.os.ParcelFileDescriptor input = intent.getParcelableExtra(
                            android.speech.RecognizerIntent.EXTRA_AUDIO_SOURCE, android.os.ParcelFileDescriptor.class);
                    assertNotNull(input);
                    assertTrue(input.getStatSize() > 0);
                    assertTrue(intent.getBooleanExtra(android.speech.RecognizerIntent.EXTRA_PREFER_OFFLINE, false));
                    this.listener = listener;
                }
                @Override public void release() { released = true; }
                void segment(String text) {
                    var result = new android.os.Bundle();
                    result.putStringArrayList(android.speech.SpeechRecognizer.RESULTS_RECOGNITION,
                            new ArrayList<>(List.of(text)));
                    listener.onSegmentResults(result);
                }
            }
            TestEngine engine = new TestEngine();
            screen.onActivity(host -> {
                VoiceTranscript transcript = new VoiceTranscript(host, worker, engine);
                View bubble = host.getLayoutInflater().inflate(R.layout.chat_voice_bubble, null);
                host.addContentView(bubble, new android.view.ViewGroup.LayoutParams(500, -2));
                bubble.findViewById(R.id.voiceTranscribe).setOnClickListener(v ->
                        transcript.toggle(bubble, 61, () -> host.session.data.voiceContent("41")));
                bubble.findViewById(R.id.voiceTranscribe).performClick();
            });
            await(screen, "decoded voice", host -> engine.listener != null);
            screen.onActivity(host -> {
                engine.segment("Xin chào");
                engine.segment("mọi người");
                engine.listener.onEndOfSegmentedSession();
                assertTrue(engine.released);
                TextView panel = host.findViewById(R.id.voiceTranscript);
                assertEquals("Xin chào mọi người", panel.getText().toString());
                host.findViewById(R.id.voiceTranscribe).performClick();
                assertFalse(panel.isShown());
                host.findViewById(R.id.voiceTranscribe).performClick();
                assertEquals("Xin chào mọi người", panel.getText().toString());
                assertFalse(playing(host));
            });
            assertEquals(List.of("/api/v1/files/41/content"), downloads);
        } finally {
            worker.shutdownNow();
        }
    }

    @Test public void transcriptionShowsInlineStatusWithoutPlayingAudio() throws Exception {
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            File draft = startRecording(screen);
            screen.onActivity(host -> dialogWithButton(host, R.string.chat_voice_stop)
                    .findViewById(android.R.id.button1).performClick());
            await(screen, "voice review", host -> review(host) != null);
            recordedAudio = java.nio.file.Files.readAllBytes(draft.toPath());
            screen.onActivity(host -> review(host).findViewById(android.R.id.button2).performClick());
            await(screen, "draft discarded", host -> !draft.exists());
            JSONObject message = new JSONObject().put("messageId", 61).put("conversationId", "17")
                    .put("sender", new JSONObject().put("userId", "3")).put("type", "VOICE")
                    .put("createdAt", "2026-12-17T18:15:45Z")
                    .put("attachments", new org.json.JSONArray().put(new JSONObject()
                            .put("kind", "VOICE").put("fileId", "41").put("durationMs", 1800)));
            screen.onActivity(host -> {
                RecyclerView list = host.findViewById(R.id.chatMessagesList);
                ((MessageAdapter) list.getAdapter()).merge(host, List.of(message), 0);
            });
            await(screen, "voice bubble", host -> host.findViewById(R.id.voiceTranscribe) != null);
            screen.onActivity(host -> {
                assertEquals("00:01", host.<TextView>findViewById(R.id.voiceClock).getText().toString());
                assertTrue(host.findViewById(R.id.voiceTranscribe).performClick());
                assertTrue(host.findViewById(R.id.voiceTranscript).isShown());
                assertFalse(playing(host));
            });
            await(screen, "transcription or device explanation", host -> {
                assertFalse(playing(host));
                TextView panel = host.findViewById(R.id.voiceTranscript);
                assertTrue(panel.isShown() && panel.length() > 0);
                return !host.getString(R.string.voice_transcribing).contentEquals(panel.getText());
            });
            if (android.speech.SpeechRecognizer.isOnDeviceRecognitionAvailable(context)) {
                assertEquals(List.of("/api/v1/files/41/content"), downloads);
            } else {
                assertTrue(downloads.isEmpty());
                screen.onActivity(host -> assertEquals(host.getString(R.string.voice_offline_unavailable),
                        host.<TextView>findViewById(R.id.voiceTranscript).getText().toString()));
            }
        }
    }

    @Test public void oldDirectVoiceAndSharedRangeBothPlayAndReleaseDownloads() throws Exception {
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            File draft = startRecording(screen);
            screen.onActivity(host -> dialogWithButton(host, R.string.chat_voice_stop)
                    .findViewById(android.R.id.button1).performClick());
            await(screen, "voice review", host -> review(host) != null);
            recordedAudio = java.nio.file.Files.readAllBytes(draft.toPath());
            java.io.ByteArrayOutputStream pcm = new java.io.ByteArrayOutputStream();
            assertTrue(VoicePcm.decode(draft.getAbsolutePath(), pcm).length > 0);
            assertTrue(pcm.size() > 0 && pcm.size() % 2 == 0);
            screen.onActivity(host -> review(host).findViewById(android.R.id.button2).performClick());
            await(screen, "draft discarded", host -> !draft.exists());
            for (int position = 0; position < 2; position++) {
                int index = position;
                JSONObject message = new JSONObject().put("messageId", 61 + index).put("conversationId", "17")
                        .put("sender", new JSONObject().put("userId", "3")).put("type", "VOICE")
                        .put("createdAt", "2026-12-17T18:15:45Z");
                if (index == 0) message.put("voice", new JSONObject().put("attachmentId", 40));
                else message.put("attachments", new org.json.JSONArray()
                        .put(new JSONObject().put("kind", "VOICE").put("fileId", "41")));
                screen.onActivity(host -> {
                    RecyclerView list = host.findViewById(R.id.chatMessagesList);
                    ((MessageAdapter) list.getAdapter()).merge(host, List.of(message), 0);
                });
                await(screen, "open voice", host -> {
                    RecyclerView list = host.findViewById(R.id.chatMessagesList);
                    RecyclerView.ViewHolder row = list.findViewHolderForAdapterPosition(index);
                    if (row == null) return false;
                    assertTrue(row.itemView.findViewById(R.id.voiceTranscribe).isShown());
                    return row.itemView.findViewById(R.id.voicePlay).performClick();
                });
                await(screen, "voice playing", ChatVoiceRotationTest::playing);
                screen.onActivity(host -> {
                    RecyclerView list = host.findViewById(R.id.chatMessagesList);
                    View row = list.findViewHolderForAdapterPosition(index).itemView;
                    assertTrue(row.findViewById(R.id.voiceWave).isEnabled());
                    assertTrue(row.findViewById(R.id.voicePlay).performClick());
                });
                await(screen, "player paused", host -> !playing(host));
            }
            assertEquals(List.of("/api/v1/direct-chat/conversations/17/messages/61/audio",
                    "/api/v1/files/41/content"), downloads);
        }
    }

    @Test public void rotationDuringSharedVoiceSendKeepsFileAndRetryIds() throws Exception {
        assertTrue(context.getResources().getBoolean(R.bool.chat_shared_voice_enabled));
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            File draft = startRecording(screen);
            screen.onActivity(host -> dialogWithButton(host, R.string.chat_voice_stop)
                    .findViewById(android.R.id.button1).performClick());
            await(screen, "review", host -> review(host) != null);
            screen.onActivity(host -> review(host).findViewById(android.R.id.button1).performClick());
            assertTrue(uploading.await(15, TimeUnit.SECONDS));
            screen.recreate();
            await(screen, "restored upload", host -> messageVisible(host.getString(R.string.chat_voice_progress, 100)));
            release.countDown();
            await(screen, "failed upload", host -> dialogWithButton(host, R.string.chat_voice_retry) != null);
            screen.recreate();
            await(screen, "restored retry", host -> dialogWithButton(host, R.string.chat_voice_retry) != null);
            incomingCall(screen);
            rejectCall(screen);
            await(screen, "retry after call", host -> dialogWithButton(host, R.string.chat_voice_retry) != null);
            assertEquals(1, attempts.size());
            assertTrue(draft.exists());
            screen.onActivity(host -> dialogWithButton(host, R.string.chat_voice_retry)
                    .findViewById(android.R.id.button1).performClick());
            await(screen, "received message", host -> {
                RecyclerView list = host.findViewById(R.id.chatMessagesList);
                MessageAdapter adapter = (MessageAdapter) list.getAdapter();
                return adapter.getItemCount() == 1 && adapter.messageIdAt(0) == 61 && !draft.exists();
            });
            assertEquals(1, uploads.get());
            assertEquals(2, attempts.size());
            assertEquals(attempts.get(0), attempts.get(1));
        }
    }

    private void incomingCall(ActivityScenario<ChatConversationActivity> screen) {
        remoteStatus = "RINGING";
        screen.onActivity(host -> host.calls.changed(29));
        await(screen, "incoming call", host -> incomingDialog() != null);
        screen.onActivity(host -> {
            assertEquals(-1, recordingSeconds(host));
            assertTrue(review(host) == null);
            assertTrue(dialogWithButton(host, R.string.chat_voice_retry) == null);
        });
    }

    private static void rejectCall(ActivityScenario<ChatConversationActivity> screen) {
        screen.onActivity(host -> incomingDialog().findViewById(R.id.rtcEndButton).performClick());
        await(screen, "rejected call", host -> !host.calls.isActive());
    }

    private static View incomingDialog() {
        for (View window : WindowInspector.getGlobalWindowViews()) {
            View accept = window.findViewById(R.id.rtcAcceptButton);
            if (accept != null && accept.isShown()) return window;
        }
        return null;
    }

    private static View endCallDialog(Context host) {
        for (View window : WindowInspector.getGlobalWindowViews()) {
            TextView end = window.findViewById(R.id.rtcEndLabel);
            if (end != null && end.isShown() && host.getString(R.string.chat_call_end).contentEquals(end.getText())) {
                return window;
            }
        }
        return null;
    }

    private File startRecording(ActivityScenario<ChatConversationActivity> screen) {
        await(screen, "record button", host -> {
            View record = host.findViewById(R.id.chatRecordButton);
            if (!host.findViewById(R.id.chatSendButton).isEnabled() || !record.isShown() || !record.isEnabled()) {
                return false;
            }
            assertTrue(record.performClick());
            return true;
        });
        await(screen, "running recording clock", host -> recordingSeconds(host) >= 1);
        Set<File> created = newRecordings();
        assertEquals(1, created.size());
        return created.iterator().next();
    }

    private Set<File> recordings() {
        File[] files = context.getCacheDir().listFiles((dir, name) ->
                name.startsWith("direct-voice-") && name.endsWith(".m4a"));
        assertNotNull(files);
        return new HashSet<>(List.of(files));
    }

    private Set<File> newRecordings() {
        Set<File> files = recordings();
        files.removeAll(existing);
        return files;
    }

    private static View dialogWithButton(Context host, int label) {
        for (View window : WindowInspector.getGlobalWindowViews()) {
            TextView button = window.findViewById(android.R.id.button1);
            if (button != null && button.isShown() && host.getString(label).contentEquals(button.getText())) {
                return window;
            }
        }
        return null;
    }

    private static int recordingSeconds(Context host) {
        View dialog = dialogWithButton(host, R.string.chat_voice_stop);
        if (dialog == null) return -1;
        TextView message = dialog.findViewById(android.R.id.message);
        Matcher clock = CLOCK.matcher(message.getText());
        return clock.find() ? Integer.parseInt(clock.group(1)) * 60 + Integer.parseInt(clock.group(2)) : -1;
    }

    private static View review(Context host) {
        View dialog = dialogWithButton(host, R.string.chat_send);
        if (dialog == null) return null;
        TextView message = dialog.findViewById(android.R.id.message);
        TextView play = dialog.findViewById(android.R.id.button3);
        return CLOCK.matcher(message.getText()).find() && dialog.findViewById(R.id.voiceWave).isShown()
                && play.isShown() && host.getString(R.string.media_play).contentEquals(play.getText()) ? dialog : null;
    }

    private static boolean playing(Context host) {
        ArrayList<View> controls = new ArrayList<>();
        for (View window : WindowInspector.getGlobalWindowViews()) {
            window.findViewsWithText(controls, host.getString(R.string.chat_voice_pause),
                    View.FIND_VIEWS_WITH_TEXT | View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        }
        return controls.stream().anyMatch(View::isShown);
    }

    private static void await(ActivityScenario<ChatConversationActivity> screen, String step,
                              Predicate<ChatConversationActivity> ready) {
        long deadline = SystemClock.uptimeMillis() + 15_000;
        AtomicBoolean done = new AtomicBoolean();
        while (SystemClock.uptimeMillis() < deadline) {
            screen.onActivity(host -> done.set(ready.test(host)));
            if (done.get()) return;
            SystemClock.sleep(40);
        }
        fail("Timed out waiting for " + step);
    }

    private Response respond(Call call, Request request) throws IOException {
        String path = request.url().encodedPath();
        if (!"example.invalid".equals(request.url().host()) || !("Bearer " + token).equals(request.header("Authorization"))) {
            throw new IOException("Unexpected request");
        }
        if (recordedAudio != null && "GET".equals(request.method()) && (path.endsWith("/audio") || path.endsWith("/content"))) {
            downloads.add(path);
            Response.Builder result = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .message("fixture").body(ResponseBody.create(recordedAudio, okhttp3.MediaType.get("audio/mp4")));
            if (path.endsWith("/audio")) return result.code(200).build();
            assertEquals("bytes=0-", request.header("Range"));
            return result.code(206).header("Content-Range",
                    "bytes 0-" + (recordedAudio.length - 1) + "/" + recordedAudio.length).build();
        }
        if ("/api/v1/webrtc/ice-servers".equals(path) && "GET".equals(request.method())) {
            iceRequests.incrementAndGet();
            iceCall = call;
            if (iceTimeout) {
                call.cancel();
                throw new java.io.InterruptedIOException("ICE timeout");
            }
            if (holdIce) {
                try {
                    if (!releaseIce.await(30, TimeUnit.SECONDS)) throw new IOException("ICE not released");
                } catch (InterruptedException interrupted) {
                    throw new IOException(interrupted);
                }
            }
            if (unavailableIce) return reply(request, 503, "{}");
            return reply(request, 200, "{\"iceServers\":[{\"urls\":[\"stun:127.0.0.1:3478\"]}]}");
        }
        if ("/api/v1/calls".equals(path) && "POST".equals(request.method())) {
            Buffer bytes = new Buffer();
            request.body().writeTo(bytes);
            try {
                JSONObject start = new JSONObject(bytes.readUtf8());
                assertEquals("3", start.get("calleeId"));
                outgoingIds.add(start.getString("clientCallId"));
            } catch (JSONException invalid) {
                throw new IOException(invalid);
            }
            if (successfulStart) {
                created.countDown();
                try {
                    if (!releaseStart.await(15, TimeUnit.SECONDS)) throw new IOException("Start not released");
                } catch (InterruptedException error) {
                    throw new IOException(error);
                }
                return reply(request, 201, "{\"callId\":\"29\",\"status\":\"RINGING\"}");
            }
            if (outgoingIds.size() == 1) throw new IOException("Lost start response");
            return reply(request, 200, "{\"callId\":\"29\",\"status\":\"RINGING\"}");
        }
        if (path.startsWith("/api/v1/calls/29")) {
            if (callsOffline && "GET".equals(request.method())) throw new IOException("Offline");
            if ("POST".equals(request.method())) {
                assertEquals(0, request.body().contentLength());
                String action = path.substring("/api/v1/calls/29/".length()).toUpperCase(java.util.Locale.ROOT);
                callActions.add(action);
                if (callsOffline) throw new IOException("Offline during call decision");
                switch (action) {
                    case "REJECT": remoteStatus = "REJECTED"; break;
                    case "ACCEPT":
                        remoteStatus = "ACCEPTED";
                        if (lostAccept) return reply(request, 409, "{\"code\":\"INVALID_CALL_STATE\"}");
                        break;
                    case "END": remoteStatus = "ENDED"; ended.countDown(); break;
                    case "CANCEL": remoteStatus = "CANCELLED"; cancelled.countDown(); break;
                    default: throw new IOException("Unexpected call action");
                }
            } else if ("GET".equals(request.method()) && path.equals("/api/v1/calls/29")) {
                callDetails.incrementAndGet();
            } else throw new IOException("Unexpected call method");
            int caller = outgoingIds.isEmpty() ? 3 : 2;
            return reply(request, 200, "{\"callId\":\"29\",\"callerId\":\"" + caller + "\",\"calleeId\":\""
                    + (5 - caller) + "\",\"acceptedBySessionId\":" + ("RINGING".equals(remoteStatus)
                    ? "null" : "\"" + winner + "\"") + ",\"status\":\"" + remoteStatus + "\""
                    + (expiresAt == null ? "" : ",\"expiresAt\":\"" + expiresAt + "\"") + "}");
        }
        if ("POST".equals(request.method()) && "/api/v1/files".equals(path)) {
            MultipartBody multipart = (MultipartBody) request.body();
            Buffer kind = new Buffer();
            Buffer audio = new Buffer();
            for (MultipartBody.Part part : multipart.parts()) {
                String name = part.headers().get("Content-Disposition");
                if (name.contains("name=\"kind\"")) part.body().writeTo(kind);
                if (name.contains("name=\"file\"")) part.body().writeTo(audio);
            }
            assertEquals("VOICE", kind.readUtf8());
            assertTrue(audio.size() > 0);
            uploads.incrementAndGet();
            return reply(request, 201, "{\"fileId\":\"41\",\"kind\":\"VOICE\"}");
        }
        if ("POST".equals(request.method()) && "/api/v1/conversations/17/messages".equals(path)) {
            Buffer bytes = new Buffer();
            request.body().writeTo(bytes);
            String uuid;
            try {
                JSONObject payload = new JSONObject(bytes.readUtf8());
                assertEquals("VOICE", payload.getString("type"));
                assertEquals("[\"41\"]", payload.getJSONArray("attachmentIds").toString());
                uuid = UUID.fromString(payload.getString("clientMessageId")).toString();
            } catch (JSONException invalid) {
                throw new IOException(invalid);
            }
            attempts.add(uuid);
            if (attempts.size() == 1) {
                uploading.countDown();
                try {
                    if (!release.await(35, TimeUnit.SECONDS)) throw new IOException("Upload not released");
                } catch (InterruptedException interrupted) {
                    throw new IOException(interrupted);
                }
                return reply(request, 503, "{}");
            }
            return reply(request, 200, "{\"messageId\":61,\"conversationId\":17,\"sender\":{\"userId\":2},"
                    + "\"type\":\"VOICE\",\"attachments\":[{\"fileId\":\"41\",\"kind\":\"VOICE\",\"durationMs\":1000}],"
                    + "\"clientMessageId\":\"" + uuid + "\",\"createdAt\":\"2026-12-17T18:15:45Z\"}");
        }
        if ("PUT".equals(request.method()) && "/api/v1/conversations/17/read".equals(path)) {
            return reply(request, 204, "");
        }
        if (!"GET".equals(request.method())) throw new IOException("Unexpected method");
        String body;
        switch (path) {
            case "/api/v1/groups/17":
                body = "{\"conversationId\":\"17\",\"status\":\"ACTIVE\",\"members\":[{\"userId\":\"2\"}]}";
                break;
            case "/api/v1/conversations/17":
                body = "{\"conversationId\":\"17\",\"type\":\"" + (groupRoom ? "GROUP" : "DIRECT") + "\",\"name\":\"Fixture\","
                        + "\"members\":[{\"userId\":\"2\"},{\"userId\":\"3\"}]}";
                break;
            case "/api/v1/conversations/17/messages":
                body = "{\"items\":[],\"hasMore\":false,\"nextCursor\":null,\"syncCursor\":null}";
                break;
            default:
                throw new IOException("Unexpected route");
        }
        return reply(request, 200, body);
    }

    private static Response reply(Request request, int status, String body) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message("fixture").body(ResponseBody.create(body, null)).build();
    }
}
