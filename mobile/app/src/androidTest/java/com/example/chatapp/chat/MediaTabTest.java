package com.example.chatapp.chat;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.Espresso.pressBack;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.replaceText;
import static androidx.test.espresso.assertion.ViewAssertions.doesNotExist;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.RootMatchers.isPlatformPopup;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Instrumentation;
import android.Manifest;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import com.example.chatapp.core.navigation.NexaNavigationBar;
import com.example.chatapp.group.GroupConversationActivity;
import com.example.chatapp.group.GroupListActivity;
import com.google.android.material.button.MaterialButton;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import okio.Buffer;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class MediaTabTest {
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final Context app = new ContextWrapper(runner.getTargetContext().getApplicationContext()) {
        @Override public void startActivity(Intent ignored) {}
    };
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger documents = new AtomicInteger();
    private final AtomicInteger photos = new AtomicInteger();
    private volatile boolean empty, failed, removed;
    private volatile String callBody;
    private final Instrumentation.ActivityMonitor picker = new Instrumentation.ActivityMonitor() {
        @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
            if (Intent.ACTION_OPEN_DOCUMENT.equals(intent.getAction())) documents.incrementAndGet();
            else if ("android.provider.action.PICK_IMAGES".equals(intent.getAction())) photos.incrementAndGet();
            else return null;
            return new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null);
        }
    };

    @Before public void setup() {
        runner.addMonitor(picker);
        OkHttpClient offline = new OkHttpClient.Builder().followRedirects(false)
                .dns(host -> { throw new java.net.UnknownHostException("Offline test"); })
                .addInterceptor(chain -> respond(chain.request())).build();
        runner.runOnMainSync(() -> ChatActivity.open(app, URI.create("https://example.invalid"),
                2, () -> "fixture", List.of(), offline));
    }

    @After public void cleanup() {
        runner.removeMonitor(picker);
        runner.runOnMainSync(ChatActivity::clearSession);
        for (Request request : requests) {
            if (request.url().encodedPath().equals("/api/v1/calls") && callBody != null) continue;
            assertEquals("GET", request.method());
        }
    }

    private void await(BooleanSupplier complete) {
        long deadline = SystemClock.uptimeMillis() + 12_000;
        while (SystemClock.uptimeMillis() < deadline) {
            runner.waitForIdleSync();
            if (complete.getAsBoolean()) return;
            SystemClock.sleep(50);
        }
        fail("Timed out waiting for Media");
    }

    private int count(String path) {
        int total = 0;
        for (Request request : requests) {
            if (request.url().encodedPath().equals("/api/v1" + path)) total++;
        }
        return total;
    }

    private ActivityScenario<MediaTabActivity> tab() {
        return ActivityScenario.launch(new Intent(app, MediaTabActivity.class));
    }

    private void chooseDirect(ActivityScenario<MediaTabActivity> screen) {
        int before = count("/conversations");
        screen.onActivity(host -> host.findViewById(R.id.mediaTargetCard).performClick());
        await(() -> count("/conversations") > before);
        onView(withText("Linh")).inRoot(isDialog()).perform(click());
    }

    @Test public void notificationPreviewSwitchPersistsLocallyAcrossRecreation() {
        boolean previous = com.example.chatapp.core.push.NotificationPreviews.enabled(app, 2);
        try (ActivityScenario<com.example.chatapp.auth.ProfileActivity> screen =
                     ActivityScenario.launch(new Intent(app, com.example.chatapp.auth.ProfileActivity.class))) {
            screen.onActivity(host -> {
                android.widget.CompoundButton toggle = host.findViewById(R.id.notificationPreviews);
                assertEquals(previous, toggle.isChecked());
                toggle.performClick();
                assertEquals(!previous, toggle.isChecked());
                assertEquals(!previous, com.example.chatapp.core.push.NotificationPreviews.enabled(app, 2));
            });
            screen.recreate();
            screen.onActivity(host -> {
                android.widget.CompoundButton toggle = host.findViewById(R.id.notificationPreviews);
                assertEquals(!previous, toggle.isChecked());
                toggle.performClick();
            });
        } finally {
            com.example.chatapp.core.push.NotificationPreviews.setEnabled(app, 2, previous);
        }
    }

    @Test public void directoryMenuKeepsGroupAndFriendActionsOnly() {
        try (ActivityScenario<ChatListActivity> screen = ActivityScenario.launch(new Intent(app, ChatListActivity.class))) {
            screen.onActivity(host -> host.findViewById(R.id.chatMore).performClick());
            onView(withText(R.string.group_ui_create)).inRoot(isPlatformPopup()).check(matches(isDisplayed()));
            onView(withText(R.string.group_requests_title)).inRoot(isPlatformPopup()).check(matches(isDisplayed()));
            onView(withText(R.string.chat_refresh)).inRoot(isPlatformPopup()).check(doesNotExist());
            pressBack();
        }
    }

    @Test public void joinDialogRejectsInvalidInputAndCancelsWithoutSending() {
        try (ActivityScenario<GroupListActivity> screen = ActivityScenario.launch(new Intent(app, GroupListActivity.class))) {
            screen.onActivity(host -> host.findViewById(R.id.groupJoinButton).performClick());
            onView(withText(R.string.group_invite_join_title)).inRoot(isDialog()).check(matches(isDisplayed()));
            onView(withId(R.id.groupInviteCode)).inRoot(isDialog()).check((input, missing) -> {
                if (missing != null) throw missing;
                assertFalse(input.isSaveEnabled());
                assertTrue(((TextView) input).getTransformationMethod() instanceof android.text.method.PasswordTransformationMethod);
            }).perform(replaceText("!"));
            onView(withId(R.id.groupInviteConfirm)).inRoot(isDialog()).perform(click());
            onView(withText(R.string.group_invite_invalid)).inRoot(isDialog()).check(matches(isDisplayed()));
            onView(withId(R.id.groupInviteCode)).inRoot(isDialog()).perform(replaceText("abc_123"));
            onView(withId(R.id.groupInviteField)).inRoot(isDialog()).check((field, missing) -> {
                if (missing != null) throw missing;
                assertNull(((com.google.android.material.textfield.TextInputLayout) field).getError());
            });
            onView(withId(R.id.groupInviteCancel)).inRoot(isDialog()).perform(click());
            onView(withId(R.id.groupJoinButton)).check(matches(isDisplayed()));
            assertEquals(0, count("/groups/join"));
        }
    }

    @Test public void fourTabsOpenGroupsWithCreateAndJoinThenBackReturnsToChat() {
        Instrumentation.ActivityMonitor opened = runner.addMonitor(GroupListActivity.class.getName(), null, false);
        try (ActivityScenario<ChatListActivity> screen = ActivityScenario.launch(new Intent(app, ChatListActivity.class))) {
            screen.onActivity(host -> {
                View tab = host.findViewById(R.id.navGroups);
                ViewGroup bar = (ViewGroup) tab.getParent();
                int[] tabs = {R.id.navCalls, R.id.navChat, R.id.navGroups, R.id.navProfile};
                assertEquals(tabs.length, bar.getChildCount());
                assertEquals(R.id.navChat, ((NexaNavigationBar) bar).selectedId());
                for (int i = 0; i < tabs.length; i++) assertEquals(tabs[i], bar.getChildAt(i).getId());
                assertTrue(tab.isShown() && tab.isEnabled() && tab.performClick());
            });
            Activity groups = runner.waitForMonitorWithTimeout(opened, 10_000);
            assertNotNull(groups);
            runner.waitForIdleSync();
            runner.runOnMainSync(() -> {
                View current = groups.findViewById(R.id.navGroups);
                assertTrue(current.isSelected());
                assertEquals(R.id.navChat, groups.getIntent().getIntExtra(NexaNavigationBar.FROM_TAB, View.NO_ID));
                assertEquals(R.id.navGroups, ((NexaNavigationBar) current.getParent()).selectedId());
                assertEquals(groups.getString(R.string.common_groups),
                        groups.<TextView>findViewById(R.id.toolbarTitle).getText().toString());
                MaterialButton create = groups.findViewById(R.id.groupCreateButton);
                MaterialButton join = groups.findViewById(R.id.groupJoinButton);
                assertTrue(create.isShown() && join.isShown());
                assertEquals(create.getCornerRadius(), join.getCornerRadius());
                assertEquals(create.getHeight(), join.getHeight());
                assertSame(create.getParent(), join.getParent());
                assertEquals(2, ((ViewGroup) create.getParent()).getChildCount());
                current.performClick();
                groups.findViewById(R.id.backButton).performClick();
            });
            runner.waitForIdleSync();
            assertEquals(1, opened.getHits());
            screen.onActivity(host -> assertTrue(host.findViewById(R.id.navChat).isSelected()));
        } finally {
            runner.removeMonitor(opened);
        }
    }

    @Test public void pagedGroupSelectionSurvivesRotationAndGalleryUsesOnlyItsRoom() {
        try (ActivityScenario<MediaTabActivity> screen = tab()) {
            screen.onActivity(host -> host.findViewById(R.id.mediaTargetCard).performClick());
            await(() -> count("/conversations") == 1);
            onView(withText(R.string.media_file_load_more)).inRoot(isDialog()).perform(click());
            await(() -> count("/conversations") == 2);
            screen.recreate();
            onView(withText(app.getString(R.string.media_group_target, "Team"))).inRoot(isDialog()).perform(click());
            screen.recreate();
            screen.onActivity(host -> {
                assertTrue(((TextView) host.findViewById(R.id.mediaTargetText)).getText().toString().contains("Team"));
                assertEquals(View.GONE, host.findViewById(R.id.mediaCallButton).getVisibility());
                host.findViewById(R.id.mediaFilesButton).performClick();
            });
            await(() -> count("/conversations/24/attachments") == 1);
            screen.recreate();
            screen.onActivity(host -> assertNotNull(host.getSupportFragmentManager().findFragmentByTag("media.gallery")));
            assertEquals(0, count("/conversations/17/attachments"));
            assertEquals(2, count("/conversations"));
        }
    }

    @Test public void errorRetryEmptyThenDirectGallery() {
        failed = true;
        try (ActivityScenario<MediaTabActivity> screen = tab()) {
            screen.onActivity(host -> host.findViewById(R.id.mediaTargetCard).performClick());
            await(() -> count("/conversations") == 1);
            empty = true;
            failed = false;
            onView(withText(R.string.media_file_retry)).inRoot(isDialog()).perform(click());
            await(() -> count("/conversations") == 2);
            onView(withText(R.string.media_targets_empty)).inRoot(isDialog())
                    .check(androidx.test.espresso.assertion.ViewAssertions.matches(
                            androidx.test.espresso.matcher.ViewMatchers.isDisplayed()));
            onView(withText(R.string.common_cancel)).inRoot(isDialog()).perform(click());
            empty = false;
            chooseDirect(screen);
            screen.onActivity(host -> {
                assertEquals(View.VISIBLE, host.findViewById(R.id.mediaCallButton).getVisibility());
                host.findViewById(R.id.mediaFilesButton).performClick();
            });
            await(() -> count("/conversations/17/attachments") == 1);
        }
    }

    private void allowMic() {
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            runner.getUiAutomation().grantRuntimePermission(app.getPackageName(), Manifest.permission.RECORD_AUDIO);
        }
    }

    @Test public void selectingDirectDoesNotCallUntilExplicitClickThenUsesPeerOnce() throws Exception {
        allowMic();
        Instrumentation.ActivityMonitor room = runner.addMonitor(ChatConversationActivity.class.getName(), null, false);
        try (ActivityScenario<MediaTabActivity> screen = tab()) {
            chooseDirect(screen);
            assertEquals(0, count("/calls"));
            screen.onActivity(host -> host.findViewById(R.id.mediaCallButton).performClick());
            Activity activity = runner.waitForMonitorWithTimeout(room, 10_000);
            assertNotNull(activity);
            await(() -> callBody != null);
            org.json.JSONObject json = new org.json.JSONObject(callBody);
            assertEquals("3", json.getString("calleeId"));
            java.util.UUID.fromString(json.getString("clientCallId"));
            runner.runOnMainSync(activity::recreate);
            await(() -> count("/conversations/17/messages") >= 2);
            assertEquals(1, count("/calls"));
        } finally {
            runner.removeMonitor(room);
        }
    }

    @Test public void voiceRequiresExplicitClickAndDoesNotUploadOnCancel() {
        allowMic();
        try (ActivityScenario<MediaTabActivity> screen = tab()) {
            chooseDirect(screen);
            screen.onActivity(host -> host.findViewById(R.id.mediaRecordButton).performClick());
            await(() -> count("/conversations/17/messages") == 1);
            await(() -> {
                java.util.concurrent.atomic.AtomicBoolean visible = new java.util.concurrent.atomic.AtomicBoolean();
                runner.runOnMainSync(() -> {
                    for (View v : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                        TextView stop = v.findViewById(android.R.id.button1);
                        if (stop != null && stop.isShown() && app.getString(R.string.chat_voice_stop).contentEquals(stop.getText())) {
                            visible.set(true);
                            v.findViewById(android.R.id.button2).performClick();
                            break;
                        }
                    }
                });
                return visible.get();
            });
            assertEquals(0, count("/files"));
        }
    }

    @Test public void groupCanChooseVisualsOnlyAfterMembershipCheck() {
        try (ActivityScenario<MediaTabActivity> screen = tab()) {
            chooseDirect(screen);
            screen.onActivity(host -> host.findViewById(R.id.mediaTargetCard).performClick());
            await(() -> count("/conversations") == 2);
            onView(withText(R.string.media_file_load_more)).inRoot(isDialog()).perform(click());
            await(() -> count("/conversations") == 3);
            onView(withText(app.getString(R.string.media_group_target, "Team"))).inRoot(isDialog()).perform(click());
            screen.onActivity(host -> {
                assertEquals(View.GONE, host.findViewById(R.id.mediaCallButton).getVisibility());
                host.findViewById(R.id.mediaGalleryButton).performClick();
            });
            await(() -> photos.get() == 1);
            assertEquals(1, count("/groups/24"));
            assertEquals(0, count("/conversations/17/messages"));
            assertEquals(0, count("/files"));
        }
    }

    @Test public void directDocumentShortcutOpensSystemPickerOnceAndNeverSendsOnCancel() {
        Instrumentation.ActivityMonitor room = runner.addMonitor(ChatConversationActivity.class.getName(), null, false);
        try (ActivityScenario<MediaTabActivity> screen = tab()) {
            chooseDirect(screen);
            screen.onActivity(host -> {
                host.findViewById(R.id.mediaDocumentButton).performClick();
                host.findViewById(R.id.mediaDocumentButton).performClick();
            });
            Activity activity = runner.waitForMonitorWithTimeout(room, 10_000);
            assertNotNull(activity);
            await(() -> documents.get() == 1);
            runner.runOnMainSync(activity::recreate);
            await(() -> count("/conversations/17/messages") >= 2);
            assertEquals(1, documents.get());
            assertEquals(0, photos.get());
            assertEquals(0, count("/files"));
        } finally {
            runner.removeMonitor(room);
        }
    }

    @Test public void removedGroupMemberCannotOpenPhotoPicker() {
        removed = true;
        Instrumentation.ActivityMonitor room = runner.addMonitor(GroupConversationActivity.class.getName(), null, false);
        try (ActivityScenario<MediaTabActivity> screen = tab()) {
            screen.onActivity(host -> host.findViewById(R.id.mediaGalleryButton).performClick());
            await(() -> count("/conversations") == 1);
            onView(withText(R.string.media_file_load_more)).inRoot(isDialog()).perform(click());
            await(() -> count("/conversations") == 2);
            onView(withText(app.getString(R.string.media_group_target, "Team"))).inRoot(isDialog()).perform(click());
            Activity activity = runner.waitForMonitorWithTimeout(room, 10_000);
            assertNotNull(activity);
            await(() -> count("/groups/24") == 1 && activity.isFinishing());
            assertEquals(0, photos.get());
            assertEquals(0, documents.get());
        } finally {
            runner.removeMonitor(room);
        }
    }

    private Response respond(Request request) throws IOException {
        if (!"example.invalid".equals(request.url().host()) || !"Bearer fixture".equals(request.header("Authorization"))) {
            throw new IOException("Unexpected media session");
        }
        requests.add(request);
        String path = request.url().encodedPath();
        String body = "{\"items\":[],\"hasMore\":false,\"nextCursor\":null,\"syncCursor\":null}";
        int code = 200;
        if ("/api/v1/calls".equals(path) && "POST".equals(request.method())) {
            Buffer payload = new Buffer();
            request.body().writeTo(payload);
            callBody = payload.readUtf8();
            code = 503;
        } else if ("/api/v1/conversations".equals(path)) {
            String cursor = request.url().queryParameter("cursor");
            if (failed) code = 503;
            else if (!empty && cursor == null) {
                body = "{\"items\":[{\"conversationId\":\"17\",\"name\":\"Linh\",\"type\":\"DIRECT\","
                        + "\"unreadCount\":0}],\"hasMore\":true,\"nextCursor\":\"a+% /=\"}";
            } else if ("a+% /=".equals(cursor)) {
                body = "{\"items\":[{\"conversationId\":\"24\",\"name\":\"Team\",\"type\":\"GROUP\","
                        + "\"unreadCount\":0}],\"hasMore\":false,\"nextCursor\":null}";
            }
        } else if (path.equals("/api/v1/groups/24")) {
            body = "{\"conversationId\":\"24\",\"status\":\"ACTIVE\",\"members\":[{\"userId\":\""
                    + (removed ? "3" : "2") + "\"}]}";
        } else if (path.equals("/api/v1/conversations/17") || path.equals("/api/v1/conversations/24")) {
            boolean group = path.endsWith("/24");
            body = "{\"conversationId\":\"" + (group ? "24" : "17") + "\",\"name\":\""
                    + (group ? "Team" : "Linh") + "\",\"type\":\"" + (group ? "GROUP" : "DIRECT")
                    + "\",\"members\":[{\"userId\":\"2\"},{\"userId\":\"3\"}]}";
        } else if (!path.endsWith("/messages") && !path.endsWith("/attachments")) {
            throw new IOException("Unexpected endpoint");
        }
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body(ResponseBody.create(body, null)).build();
    }
}
