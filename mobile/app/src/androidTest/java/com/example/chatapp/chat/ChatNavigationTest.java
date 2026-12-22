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
public class ChatNavigationTest {
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final Context app = new ContextWrapper(runner.getTargetContext().getApplicationContext()) {
        @Override public void startActivity(Intent ignored) {}
    };
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger documents = new AtomicInteger();
    private final AtomicInteger photos = new AtomicInteger();
    private volatile boolean removed;
    private volatile boolean failNextSync;
    private volatile int galleryStatus;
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

    private ActivityScenario<ChatConversationActivity> room(boolean group) {
        Intent intent = group ? GroupConversationActivity.intent(app, 24, 0)
                : ChatConversationActivity.intent(app, 17, 0);
        return ActivityScenario.launch(intent);
    }

    private void clickWhenReady(ActivityScenario<ChatConversationActivity> screen, int button) {
        if (app.getResources().getConfiguration().screenWidthDp < 420
                && (button == R.id.chatPhotoButton || button == R.id.chatAttachButton)) {
            clickCompactPicker(screen, button);
            return;
        }
        if (button == R.id.chatCallButton && app.getResources().getConfiguration().screenWidthDp < 355) {
            clickWhenReady(screen, R.id.chatMenuButton);
            onView(withText(R.string.chat_call)).inRoot(isPlatformPopup()).perform(click());
            return;
        }
        await(() -> {
            boolean[] clicked = {false};
            screen.onActivity(host -> {
                View action = host.findViewById(button);
                clicked[0] = action.isShown() && action.isEnabled() && action.performClick();
            });
            return clicked[0];
        });
    }

    private void clickCompactPicker(ActivityScenario<ChatConversationActivity> screen, int button) {
        await(() -> {
            boolean[] clicked = {false};
            screen.onActivity(host -> {
                View attach = host.findViewById(R.id.chatAttachButton);
                clicked[0] = attach.isEnabled() && attach.performClick();
            });
            return clicked[0];
        });
        onView(withText(button == R.id.chatPhotoButton ? R.string.chat_image : R.string.chat_file))
                .inRoot(isPlatformPopup()).perform(click());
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

    @Test public void groupMenuShowsOnlyGroupFiles() {
        checkGallery(true);
    }

    @Test public void directMenuShowsOnlyDirectFiles() {
        checkGallery(false);
    }

    private void checkGallery(boolean group) {
        int id = group ? 24 : 17;
        try (ActivityScenario<ChatConversationActivity> screen = room(group)) {
            await(() -> count("/conversations/" + id + "/messages") >= 1);
            clickWhenReady(screen, R.id.chatMenuButton);
            assertEquals(0, count("/conversations/" + id + "/attachments"));
            onView(withText(R.string.shared_images)).inRoot(isPlatformPopup()).check(matches(isDisplayed()));
            onView(withText(R.string.shared_links)).inRoot(isPlatformPopup()).check(matches(isDisplayed()));
            onView(withText(R.string.shared_files)).inRoot(isPlatformPopup()).perform(click());
            await(() -> count("/conversations/" + id + "/attachments") == 1);
            screen.onActivity(host -> {
                assertEquals(group, host instanceof GroupConversationActivity);
                var gallery = host.getSupportFragmentManager().findFragmentByTag("media.gallery");
                assertTrue(gallery instanceof com.example.chatapp.media.MediaGalleryDialog);
                assertNotNull(gallery.requireView().findViewById(R.id.mediaFileSearch));
                assertNotNull(gallery.requireView().findViewById(R.id.mediaFileContainer));
            });
            assertEquals(0, count("/conversations/" + (group ? 17 : 24) + "/attachments"));
        }
    }

    @Test public void failedForwardSyncRetriesWithoutAnotherEventOrMemberReload() {
        try (ActivityScenario<ChatConversationActivity> screen = room(false)) {
            await(() -> count("/conversations/17/messages") == 1);
            failNextSync = true;
            screen.onActivity(ChatConversationActivity::refresh);
            await(() -> count("/conversations/17/messages") == 3);
            assertEquals(1, count("/conversations/17"));
        }
    }

    @Test public void galleryAccessLossHidesRetryButServiceFailureAllowsIt() {
        for (int status : new int[]{403, 503}) {
            galleryStatus = status;
            try (ActivityScenario<ChatConversationActivity> screen = room(true)) {
                clickWhenReady(screen, R.id.chatMenuButton);
                onView(withText(R.string.shared_files)).inRoot(isPlatformPopup()).perform(click());
                await(() -> {
                    boolean[] rendered = {false};
                    screen.onActivity(host -> {
                        var gallery = host.getSupportFragmentManager().findFragmentByTag("media.gallery");
                        if (gallery == null || gallery.getView() == null) return;
                        View root = gallery.requireView();
                        android.widget.TextView empty = root.findViewById(R.id.mediaFileEmpty);
                        rendered[0] = empty.isShown() && empty.getText().toString().equals(host.getString(
                                status == 403 ? R.string.media_gallery_denied : R.string.media_file_load_failed))
                                && root.findViewById(R.id.mediaFileMore).isShown() == (status == 503);
                    });
                    return rendered[0];
                });
            }
        }
    }

    private void allowMic() {
        if (app.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            runner.getUiAutomation().grantRuntimePermission(app.getPackageName(), Manifest.permission.RECORD_AUDIO);
        }
    }

    @Test public void selectingDirectDoesNotCallUntilExplicitClickThenUsesPeerOnce() throws Exception {
        allowMic();
        try (ActivityScenario<ChatConversationActivity> screen = room(false)) {
            await(() -> count("/conversations/17/messages") >= 1);
            assertEquals(0, count("/calls"));
            clickWhenReady(screen, R.id.chatCallButton);
            await(() -> callBody != null);
            org.json.JSONObject json = new org.json.JSONObject(callBody);
            assertEquals("3", json.getString("calleeId"));
            java.util.UUID.fromString(json.getString("clientCallId"));
            screen.recreate();
            await(() -> count("/conversations/17/messages") >= 2);
            assertEquals(1, count("/calls"));
        }
    }

    @Test public void voiceRequiresExplicitClickAndDoesNotUploadOnCancel() {
        allowMic();
        try (ActivityScenario<ChatConversationActivity> screen = room(false)) {
            clickWhenReady(screen, R.id.chatRecordButton);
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
        try (ActivityScenario<ChatConversationActivity> screen = room(true)) {
            clickWhenReady(screen, R.id.chatPhotoButton);
            await(() -> photos.get() == 1);
            assertEquals(1, count("/groups/24"));
            assertEquals(0, count("/conversations/17/messages"));
            assertEquals(0, count("/files"));
        }
    }

    @Test public void directDocumentPickerDoesNotReopenOrSendOnCancel() {
        try (ActivityScenario<ChatConversationActivity> screen = room(false)) {
            clickWhenReady(screen, R.id.chatAttachButton);
            await(() -> documents.get() == 1);
            screen.recreate();
            await(() -> count("/conversations/17/messages") >= 2);
            assertEquals(1, documents.get());
            assertEquals(0, photos.get());
            assertEquals(0, count("/files"));
        }
    }

    @Test public void removedGroupMemberCannotOpenPhotoPicker() {
        removed = true;
        try (ActivityScenario<ChatConversationActivity> screen = room(true)) {
            clickWhenReady(screen, R.id.chatPhotoButton);
            await(() -> count("/groups/24") == 1
                    && screen.getState() == androidx.lifecycle.Lifecycle.State.DESTROYED);
            assertEquals(0, photos.get());
            assertEquals(0, documents.get());
            assertEquals(0, count("/files"));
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
            body = "{\"items\":[{\"conversationId\":\"17\",\"name\":\"Linh\",\"type\":\"DIRECT\","
                    + "\"unreadCount\":0}],\"hasMore\":false,\"nextCursor\":null}";
        } else if (path.equals("/api/v1/groups/24")) {
            body = "{\"conversationId\":\"24\",\"status\":\"ACTIVE\",\"members\":[{\"userId\":\""
                    + (removed ? "3" : "2") + "\"}]}";
        } else if (path.equals("/api/v1/conversations/17") || path.equals("/api/v1/conversations/24")) {
            boolean group = path.endsWith("/24");
            body = "{\"conversationId\":\"" + (group ? "24" : "17") + "\",\"name\":\""
                    + (group ? "Team" : "Linh") + "\",\"type\":\"" + (group ? "GROUP" : "DIRECT")
                    + "\",\"members\":[{\"userId\":\"2\"},{\"userId\":\"3\"}]}";
        } else if (path.endsWith("/messages") && failNextSync) {
            failNextSync = false;
            code = 503;
        } else if (path.endsWith("/attachments") && galleryStatus != 0) {
            code = galleryStatus;
        } else if (!path.endsWith("/messages") && !path.endsWith("/attachments")) {
            throw new IOException("Unexpected endpoint");
        }
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body(ResponseBody.create(body, null)).build();
    }
}
