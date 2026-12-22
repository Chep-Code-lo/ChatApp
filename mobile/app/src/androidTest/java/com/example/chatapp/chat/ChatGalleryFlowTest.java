package com.example.chatapp.chat;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.RootMatchers.isPlatformPopup;
import static androidx.test.espresso.matcher.ViewMatchers.isDisplayed;
import static androidx.test.espresso.matcher.ViewMatchers.withText;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.widget.TextView;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import com.example.chatapp.media.MediaGalleryDialog;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class ChatGalleryFlowTest {
    private static final String ROOM = "/api/v1/conversations/17";
    private static final String GALLERY = ROOM + "/attachments";
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final List<Request> requests = new CopyOnWriteArrayList<>();

    @After public void clearSession() {
        runner.runOnMainSync(ChatActivity::clearSession);
    }

    @Test public void directMenuOpensOnlyTheRoomGalleryAndRebindsAfterRotation() {
        Context context = new ContextWrapper(runner.getTargetContext().getApplicationContext()) {
            @Override public void startActivity(Intent intent) {} // Launch the room directly.
        };
        OkHttpClient offline = new OkHttpClient.Builder().followRedirects(false)
                .addInterceptor(chain -> fixture(chain.request())).build();
        runner.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"),
                2, () -> "fixture", List.of(), offline));
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            await(screen, host -> host.findViewById(R.id.chatSendButton).isEnabled());
            screen.onActivity(host -> {
                View menu = host.findViewById(R.id.chatMenuButton);
                assertTrue(menu.isShown() && menu.isEnabled());
                assertTrue(menu.performClick());
            });
            assertEquals(0, galleryRequests());
            onView(withText(R.string.shared_images)).inRoot(isPlatformPopup()).check(matches(isDisplayed()));
            onView(withText(R.string.shared_links)).inRoot(isPlatformPopup()).check(matches(isDisplayed()));
            onView(withText(R.string.shared_files)).inRoot(isPlatformPopup()).perform(click());
            await(screen, ChatGalleryFlowTest::fileVisible);
            assertEquals(1, galleryRequests());
            screen.recreate();
            await(screen, ChatGalleryFlowTest::fileVisible);
            androidx.test.espresso.Espresso.pressBack();
            await(screen, host -> host.getSupportFragmentManager().findFragmentByTag("media.gallery") == null);
            screen.onActivity(host -> host.findViewById(R.id.chatMenuButton).performClick());
            onView(withText(R.string.shared_links)).inRoot(isPlatformPopup()).perform(click());
            onView(withText(R.string.links_heading)).check(matches(isDisplayed()));
        }
        // A standalone gallery may refresh its first page when it rechecks the session.
        assertTrue(galleryRequests() <= 2);
        for (Request request : requests) {
            assertEquals("GET", request.method());
            assertEquals("Bearer fixture", request.header("Authorization"));
            assertEquals("example.invalid", request.url().host());
            String path = request.url().encodedPath();
            if (GALLERY.equals(path)) {
                assertEquals("type=FILE&limit=20", request.url().encodedQuery());
            } else if ((ROOM + "/call-history").equals(path)) {
                assertEquals("limit=30", request.url().encodedQuery());
            } else if ("/api/v1/friend-activity".equals(path)) {
                assertEquals("received", request.url().queryParameter("view"));
                assertEquals("3", request.url().queryParameter("peer"));
                assertEquals("1", request.url().queryParameter("limit"));
            } else {
                assertTrue("Unexpected route " + path, ROOM.equals(path) || (ROOM + "/messages").equals(path));
            }
        }
    }

    private long galleryRequests() {
        return requests.stream().filter(request -> GALLERY.equals(request.url().encodedPath())).count();
    }

    private static boolean fileVisible(ChatConversationActivity host) {
        Fragment gallery = host.getSupportFragmentManager().findFragmentByTag("media.gallery");
        if (!(gallery instanceof MediaGalleryDialog) || !gallery.isResumed() || gallery.getView() == null) return false;
        RecyclerView list = gallery.requireView().findViewById(R.id.mediaFileContainer);
        RecyclerView.ViewHolder row = list.findViewHolderForAdapterPosition(0);
        return row != null && row.itemView.isShown() && row.itemView.isClickable()
                && "notes.txt".contentEquals(row.itemView.<TextView>findViewById(R.id.mediaItemName).getText());
    }

    private void await(ActivityScenario<ChatConversationActivity> screen, Predicate<ChatConversationActivity> ready) {
        AtomicBoolean done = new AtomicBoolean();
        long deadline = SystemClock.uptimeMillis() + 10_000;
        while (SystemClock.uptimeMillis() < deadline) {
            screen.onActivity(host -> done.set(ready.test(host)));
            if (done.get()) return;
            SystemClock.sleep(30);
        }
        fail("Timed out waiting for the room or gallery after " + requests.size() + " requests");
    }

    private Response fixture(Request request) {
        requests.add(request);
        String body = null;
        switch (request.url().encodedPath()) {
            case ROOM:
                body = "{\"conversationId\":\"17\",\"type\":\"DIRECT\",\"name\":\"Fixture\","
                        + "\"members\":[{\"userId\":\"2\"},{\"userId\":\"3\"}]}";
                break;
            case ROOM + "/call-history":
            case "/api/v1/friend-activity":
                body = "{\"items\":[],\"hasMore\":false,\"nextCursor\":null}";
                break;
            case ROOM + "/messages":
                body = "{\"items\":[],\"hasMore\":false,\"nextCursor\":null,\"syncCursor\":null}";
                break;
            case GALLERY:
                body = "{\"items\":[{\"messageId\":\"72\",\"senderId\":\"3\",\"createdAt\":\"2026-12-17T18:15:45Z\","
                        + "\"attachment\":{\"fileId\":\"9007199254740993\",\"kind\":\"FILE\",\"originalName\":\"notes.txt\","
                        + "\"mimeType\":\"text/plain\",\"sizeBytes\":5,\"thumbnailAvailable\":false}}],"
                        + "\"nextCursor\":null,\"hasMore\":false}";
                break;
        }
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(body == null ? 400 : 200).message("fixture")
                .body(ResponseBody.create(body == null ? "{}" : body, null)).build();
    }
}
