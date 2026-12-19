package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.Manifest;
import android.app.Instrumentation;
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
    private final AtomicInteger callDetails = new AtomicInteger();
    private volatile boolean callsOffline;
    private final AtomicInteger iceRequests = new AtomicInteger();
    private final CountDownLatch releaseIce = new CountDownLatch(1);
    private final CountDownLatch ended = new CountDownLatch(1);
    private volatile boolean holdIce, unavailableIce, iceTimeout;
    private volatile Call iceCall;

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
                2, () -> "fixture", servers, offline));
    }

    @After public void cleanup() {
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
            screen.onActivity(host -> dialogWithButton(host, R.string.chat_call_accept)
                    .findViewById(android.R.id.button1).performClick());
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
                endCallDialog(host).findViewById(android.R.id.button2).performClick();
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
            screen.onActivity(host -> endCallDialog(host).findViewById(android.R.id.button2).performClick());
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
            await(screen, "restored ring", host -> dialogWithButton(host, R.string.chat_call_accept) != null);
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
            screen.onActivity(host -> endCallDialog(host).findViewById(android.R.id.button2).performClick());
            await(screen, "ended once", host -> !host.calls.isActive());
            assertEquals(List.of("ACCEPT", "END"), callActions);
        }
    }

    private static boolean audioReady(ChatConversationActivity host) {
        View dialog = endCallDialog(host);
        return dialog != null && dialog.findViewById(R.id.mediaCallMicButton).isEnabled();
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
                dialog.findViewById(android.R.id.button2).performClick();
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
                dialog.findViewById(android.R.id.button2).performClick();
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

    @Test public void outgoingRetryKeepsUuidAndRemoteHangupCancelsSingleIceRequest() {
        holdIce = true;
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            screen.onActivity(host -> host.findViewById(R.id.chatCallButton).performClick());
            await(screen, "first start failed", host -> outgoingIds.size() == 1 && !host.calls.isActive());
            screen.onActivity(host -> host.findViewById(R.id.chatCallButton).performClick());
            await(screen, "retry ringing", host -> outgoingIds.size() == 2 && host.calls.isActive()
                    && messageVisible(host.getString(R.string.chat_call_outgoing)));
            assertEquals(outgoingIds.get(0), UUID.fromString(outgoingIds.get(1)).toString());
            assertEquals(0, iceRequests.get());
            remoteStatus = "ACCEPTED";
            screen.onActivity(host -> {
                host.calls.changed(29);
                host.calls.changed(29);
            });
            await(screen, "one ICE setup after duplicate accept", host -> callDetails.get() == 2 && iceCall != null);
            remoteStatus = "ENDED";
            screen.onActivity(host -> host.calls.changed(29));
            await(screen, "remote hangup", host -> !host.calls.isActive());
            assertTrue(iceCall.isCanceled());
            assertEquals(1, iceRequests.get());
            assertTrue(callActions.isEmpty());
        }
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
                screen.onActivity(host -> dialogWithButton(host, R.string.chat_call_accept)
                        .findViewById(android.R.id.button1).performClick());
                await(screen, "failed ICE setup", host -> !host.calls.isActive());
                assertEquals(attempt, iceRequests.get());
            }
            assertEquals(List.of("ACCEPT", "FAILED", "ACCEPT", "FAILED"), callActions);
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
            screen.onActivity(host -> dialogWithButton(host, R.string.chat_call_accept)
                    .findViewById(android.R.id.button1).performClick());
            await(screen, "injected ICE", host -> endCallDialog(host) != null
                    && host.getSystemService(AudioManager.class).getMode() == AudioManager.MODE_IN_COMMUNICATION);
            screen.onActivity(host -> endCallDialog(host).findViewById(android.R.id.button2).performClick());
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
            screen.onActivity(host -> dialogWithButton(host, R.string.chat_call_accept)
                    .findViewById(android.R.id.button1).performClick());
            await(screen, "draft after ICE timeout", host -> !host.calls.isActive() && review(host) != null);
            assertTrue(draft.exists());
            assertEquals(List.of("ACCEPT", "FAILED"), callActions);
            assertEquals(1, iceRequests.get());
        }
    }

    private void acceptCall(ActivityScenario<ChatConversationActivity> screen) {
        assertEquals(0, iceRequests.get());
        screen.onActivity(host -> dialogWithButton(host, R.string.chat_call_accept)
                .findViewById(android.R.id.button1).performClick());
        await(screen, "ICE request after acceptance", host -> iceCall != null && endCallDialog(host) != null);
    }

    @Test public void rotationDuringDirectUploadAndRetryDoesNotResendAutomatically() throws Exception {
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
            assertEquals(2, attempts.size());
            assertEquals(attempts.get(0), attempts.get(1));
        }
    }

    private static void incomingCall(ActivityScenario<ChatConversationActivity> screen) {
        screen.onActivity(host -> host.calls.changed(29));
        await(screen, "incoming call", host -> dialogWithButton(host, R.string.chat_call_accept) != null);
        screen.onActivity(host -> {
            assertEquals(-1, recordingSeconds(host));
            assertTrue(review(host) == null);
            assertTrue(dialogWithButton(host, R.string.chat_voice_retry) == null);
        });
    }

    private static void rejectCall(ActivityScenario<ChatConversationActivity> screen) {
        screen.onActivity(host -> dialogWithButton(host, R.string.chat_call_accept)
                .findViewById(android.R.id.button2).performClick());
        await(screen, "rejected call", host -> !host.calls.isActive());
    }

    private static View endCallDialog(Context host) {
        for (View window : WindowInspector.getGlobalWindowViews()) {
            TextView end = window.findViewById(android.R.id.button2);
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
        return host.getString(R.string.media_record_stopped).contentEquals(message.getText())
                && play.isShown() && host.getString(R.string.media_play).contentEquals(play.getText()) ? dialog : null;
    }

    private static boolean playing(Context host) {
        ArrayList<View> controls = new ArrayList<>();
        for (View window : WindowInspector.getGlobalWindowViews()) {
            window.findViewsWithText(controls, host.getString(R.string.chat_voice_pause), View.FIND_VIEWS_WITH_TEXT);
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
        if (!"example.invalid".equals(request.url().host()) || !"Bearer fixture".equals(request.header("Authorization"))) {
            throw new IOException("Unexpected request");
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
        if (callsOffline && "/api/v1/direct-chat/calls/active".equals(path)) {
            throw new IOException("Offline during call refresh");
        }
        if ("/api/v1/direct-chat/conversations/17/calls".equals(path) && "POST".equals(request.method())) {
            Buffer bytes = new Buffer();
            request.body().writeTo(bytes);
            try {
                outgoingIds.add(new JSONObject(bytes.readUtf8()).getString("clientCallId"));
            } catch (JSONException invalid) {
                throw new IOException(invalid);
            }
            if (outgoingIds.size() == 1) throw new IOException("Lost start response");
            return reply(request, 200, "{\"callId\":29,\"callerId\":2,\"status\":\"RINGING\"}");
        }
        if ("/api/v1/direct-chat/calls/29".equals(path)) {
            String status = remoteStatus;
            if ("POST".equals(request.method())) {
                Buffer buffer = new Buffer();
                request.body().writeTo(buffer);
                try {
                    String action = new JSONObject(buffer.readUtf8()).getString("action");
                    callActions.add(action);
                    if (callsOffline) throw new IOException("Offline during call decision");
                    switch (action) {
                        case "REJECT": status = "REJECTED"; break;
                        case "ACCEPT": status = "ACCEPTED"; break;
                        case "END": status = "ENDED"; ended.countDown(); break;
                        case "FAILED": status = "FAILED"; break;
                        default: throw new IOException("Unexpected call action");
                    }
                } catch (JSONException invalid) {
                    throw new IOException(invalid);
                }
            } else if ("GET".equals(request.method())) {
                callDetails.incrementAndGet();
            } else {
                throw new IOException("Unexpected call method");
            }
            int caller = outgoingIds.isEmpty() ? 3 : 2;
            return reply(request, 200, "{\"callId\":29,\"callerId\":" + caller + ",\"status\":\"" + status + "\"}");
        }
        if ("POST".equals(request.method()) && "/api/v1/direct-chat/conversations/17/voice".equals(path)) {
            MultipartBody multipart = (MultipartBody) request.body();
            Buffer id = new Buffer();
            for (MultipartBody.Part part : multipart.parts()) {
                if (part.headers().get("Content-Disposition").contains("name=\"clientMessageId\"")) {
                    part.body().writeTo(id);
                } else {
                    part.body().writeTo(new Buffer());
                }
            }
            String uuid = id.readUtf8();
            if (uuid.isEmpty()) throw new IOException("Missing clientMessageId");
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
                    + "\"type\":\"VOICE\",\"voice\":{\"attachmentId\":41,\"durationMs\":1000},"
                    + "\"clientMessageId\":\"" + uuid + "\",\"createdAt\":\"2026-12-17T18:15:45Z\"}");
        }
        if ("PUT".equals(request.method()) && "/api/v1/conversations/17/read".equals(path)) {
            return reply(request, 204, "");
        }
        if (!"GET".equals(request.method())) throw new IOException("Unexpected method");
        String body;
        switch (path) {
            case "/api/v1/conversations/17":
                body = "{\"conversationId\":\"17\",\"type\":\"DIRECT\",\"name\":\"Fixture\","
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
