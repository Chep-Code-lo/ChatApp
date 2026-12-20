package com.example.chatapp.chat;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import com.example.chatapp.R;
import com.example.chatapp.group.GroupConversationActivity;
import com.example.chatapp.group.GroupDetailActivity;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class AvatarNavigationTest {
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final Context app = new ContextWrapper(runner.getTargetContext().getApplicationContext()) {
        @Override public void startActivity(Intent ignored) {}
    };
    private final List<String> paths = new CopyOnWriteArrayList<>();
    private volatile boolean wrongUser;

    @Before public void open() {
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            String path = chain.request().url().encodedPath();
            paths.add(path);
            String body = "{\"items\":[],\"hasMore\":false}";
            if (path.equals("/api/v1/conversations")) {
                body = "{\"items\":[{\"conversationId\":\"17\",\"type\":\"DIRECT\",\"name\":\"Lan\","
                        + "\"unreadCount\":0}],\"hasMore\":false}";
            } else if (path.equals("/api/v1/conversations/17")) {
                body = "{\"conversationId\":\"17\",\"name\":\"Lan\",\"type\":\"DIRECT\","
                        + "\"members\":[{\"userId\":\"3\"},{\"userId\":\"2\"}]}";
            } else if (path.equals("/api/v1/conversations/42") || path.equals("/api/v1/groups/42")) {
                body = "{\"conversationId\":\"42\",\"name\":\"Team\",\"type\":\"GROUP\",\"status\":\"ACTIVE\","
                        + "\"members\":[{\"userId\":\"2\",\"displayName\":\"An\",\"role\":\"MEMBER\"},"
                        + "{\"userId\":\"3\",\"displayName\":\"Lan\",\"role\":\"OWNER\"}]}";
            } else if (path.equals("/api/v1/users/3")) {
                body = "{\"userId\":\"" + (wrongUser ? "4" : "3") + "\",\"displayName\":\"Lan\",\"bio\":\"Hello\"}";
            }
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("fixture").body(ResponseBody.create(body, null)).build();
        }).build();
        runner.runOnMainSync(() -> ChatActivity.open(app, URI.create("https://example.invalid"),
                2, () -> "fixture", List.of(), offline, ChatRealtimeConnectionTest.Socket::new));
    }

    @After public void close() {
        runner.runOnMainSync(ChatActivity::clearSession);
    }

    @Test public void groupHeaderOpensDetailsThenMemberOpensReadOnlyProfile() {
        try (ActivityScenario<GroupConversationActivity> ignored =
                     ActivityScenario.launch(GroupConversationActivity.intent(app, 42, 0))) {
            click(GroupConversationActivity.class, R.id.chatConversationAvatar);
            await(GroupDetailActivity.class, a -> text(a, R.id.groupDetailName, "Team")
                    && a.findViewById(R.id.groupDetailAvatar).isShown()
                    && !a.findViewById(R.id.groupDetailAvatar).isClickable()
                    && !a.findViewById(R.id.groupRenameButton).isShown()
                    && !a.findViewById(R.id.groupChangePhotoButton).isShown()
                    && !a.findViewById(R.id.groupDetailAddMemberButton).isShown()
                    && text(a, R.id.groupPersonName, "Lan"));
            click(GroupDetailActivity.class, R.id.groupPersonAvatar);
            verifyProfile();
            click(PublicProfileActivity.class, R.id.backButton);
            click(GroupDetailActivity.class, R.id.backButton);
            await(GroupConversationActivity.class, a -> true);
            assertTrue(paths.contains("/api/v1/groups/42"));
        }
    }

    @Test public void directHeaderUsesPeerAndRejectsMismatchedProfileUntilRetry() {
        wrongUser = true;
        try (ActivityScenario<ChatConversationActivity> ignored =
                     ActivityScenario.launch(ChatConversationActivity.intent(app, 17, 0))) {
            click(ChatConversationActivity.class, R.id.chatConversationAvatar);
            await(PublicProfileActivity.class, a -> a.findViewById(R.id.publicProfileRetry).isShown()
                    && !a.findViewById(R.id.publicProfileContent).isShown());
            wrongUser = false;
            click(PublicProfileActivity.class, R.id.publicProfileRetry);
            verifyProfile();
            click(PublicProfileActivity.class, R.id.backButton);
            await(ChatConversationActivity.class, a -> true);
        }
    }

    @Test public void directRowResolvesConversationBeforeOpeningPeer() {
        try (ActivityScenario<ChatListActivity> ignored =
                     ActivityScenario.launch(new Intent(app, ChatListActivity.class))) {
            click(ChatListActivity.class, R.id.chatRowAvatar);
            verifyProfile();
            assertTrue(paths.contains("/api/v1/conversations/17"));
            click(PublicProfileActivity.class, R.id.backButton);
            await(ChatListActivity.class, a -> true);
        }
    }

    private void verifyProfile() {
        await(PublicProfileActivity.class, a -> text(a, R.id.publicProfileName, "Lan")
                && text(a, R.id.publicProfileBio, "Hello") && a.findViewById(R.id.authEditProfileButton) == null);
        assertTrue(paths.contains("/api/v1/users/3"));
        assertFalse(paths.contains("/api/v1/users/17"));
        assertFalse(paths.contains("/api/v1/users/me"));
    }

    private static boolean text(Activity activity, int id, String value) {
        TextView view = activity.findViewById(id);
        return view != null && view.isShown() && value.contentEquals(view.getText());
    }

    private void click(Class<?> screen, int id) {
        await(screen, a -> {
            View v = a.findViewById(id);
            return v != null && v.isShown() && v.isClickable() && v.performClick();
        });
    }

    private void await(Class<?> screen, Predicate<Activity> ready) {
        long deadline = SystemClock.uptimeMillis() + 10_000;
        while (SystemClock.uptimeMillis() < deadline) {
            boolean[] done = {false};
            runner.runOnMainSync(() -> {
                for (Activity a : ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)) {
                    if (a.getClass() == screen && !a.isFinishing()) done[0] = ready.test(a);
                }
            });
            if (done[0]) return;
            SystemClock.sleep(30);
        }
        fail("Timed out on " + screen.getSimpleName());
    }
}
