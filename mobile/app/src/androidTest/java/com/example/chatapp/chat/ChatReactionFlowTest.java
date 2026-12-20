package com.example.chatapp.chat;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.view.inspector.WindowInspector;
import android.widget.ListView;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import com.example.chatapp.group.GroupConversationActivity;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class ChatReactionFlowTest {
    private static final String ROOM = "/api/v1/conversations/17";
    private static final String MESSAGE = "/api/v1/messages/9007199254740993";
    private static final String CURSOR = "more +%/=";
    private static final String EVENT = "message.reaction.updated";
    private static final String ID = "9007199254740993";
    private static final String BASE = "\"conversationId\":\"17\",\"messageId\":\"" + ID
            + "\",\"type\":\"TEXT\",\"text\":\"Hello\",\"sender\":{\"userId\":\"3\",\"displayName\":\"Lan\"},"
            + "\"attachments\":[],\"forwardedFrom\":{\"senderName\":\"Mai\"},\"reactionSummary\":";
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final CountDownLatch writing = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private volatile String counts = "{}";
    private volatile boolean shifted;
    private boolean group;
    private boolean own;

    @After public void clearSession() {
        release.countDown();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(ChatActivity::clearSession);
    }

    @Test public void directReactBefore204ChangeAndRemoveWhileSocketIsOffline() throws Exception {
        try (var screen = launch()) {
            openMenu(screen);
            onView(withText("👍")).inRoot(isDialog()).perform(click());
            assertTrue(writing.await(10, TimeUnit.SECONDS));
            JSONObject reaction = event("17", "2", "👍", counts);
            JSONObject foreign = event("18", "3", "😂", "{\"😂\":4}");
            screen.onActivity(host -> {
                host.onChatEvent(EVENT, reaction);
                host.onChatEvent(EVENT, reaction);
                host.onChatEvent(EVENT, foreign);
            });
            expect(screen, "👍 1");
            release.countDown();
            openMenu(screen);
            onView(withText("❤️")).inRoot(isDialog()).perform(click());
            expect(screen, "❤️ 1");
            openMenu(screen);
            onView(withText(R.string.chat_reaction_remove)).inRoot(isDialog()).perform(click());
            expect(screen, "");
            assertEquals(2, detailRequests());
            List<Request> writes = requests.stream().filter(r -> !"GET".equals(r.method())).collect(java.util.stream.Collectors.toList());
            assertEquals(3, writes.size());
            assertEquals("PUT", writes.get(0).method());
            assertEquals("PUT", writes.get(1).method());
            assertEquals("DELETE", writes.get(2).method());
            assertEquals("👍", payload(writes.get(0)).getString("emoji"));
            assertEquals("❤️", payload(writes.get(1)).getString("emoji"));
            for (Request request : writes) {
                assertEquals(MESSAGE + "/reactions/me", request.url().encodedPath());
                assertEquals("Bearer fixture", request.header("Authorization"));
            }
            screen.recreate();
            expect(screen, "");
            assertEquals(2, detailRequests());
        }
    }

    @Test public void outgoingBadgeStaysOnShortBubbleWhenCountsChangeAndAfterRemoval() throws Exception {
        own = true;
        counts = "{\"👍\":1}";
        try (var screen = launch()) {
            expect(screen, "👍 1");
            JSONObject multiple = event("17", "3", "😂", "{\"👍\":12,\"😂\":3}");
            screen.onActivity(host -> host.onChatEvent(EVENT, multiple));
            expect(screen, "👍 12   😂 3");
            JSONObject removed = event("17", "3", null, "{}");
            screen.onActivity(host -> host.onChatEvent(EVENT, removed));
            expect(screen, "");
            screen.onActivity(host -> host.onChatEvent(EVENT, multiple));
            expect(screen, "👍 12   😂 3");
        }
    }

    @Test public void groupRefreshesVisiblePageAndListsPeopleByOpaqueCursor() throws Exception {
        group = true;
        counts = "{\"👍\":1}";
        try (var screen = launch()) {
            expect(screen, "👍 1");
            counts = "{\"👍\":2}";
            screen.onActivity(ChatActivity::onChatConnected);
            expect(screen, "👍 2");
            screen.onActivity(host -> assertTrue(host.findViewById(R.id.chatMessageReactions).performClick()));
            await(screen, "first page", host -> people().size() == 1 && people().get(0).contains("Lan"));
            onView(withText(R.string.chat_reaction_more)).inRoot(isDialog()).perform(click());
            await(screen, "second page", host -> people().size() == 2 && people().get(1).contains("Huy"));
            List<Request> pages = requests.stream().filter(r -> r.url().encodedPath().endsWith("/reactions")).collect(java.util.stream.Collectors.toList());
            assertEquals(2, pages.size());
            assertNull(pages.get(0).url().queryParameter("cursor"));
            assertEquals(CURSOR, pages.get(1).url().queryParameter("cursor"));
            assertEquals("20", pages.get(0).url().queryParameter("limit"));
            onView(withText(R.string.chat_close)).inRoot(isDialog()).perform(click());
            JSONObject removed = event("17", "3", null, "{}");
            screen.onActivity(host -> host.onChatEvent(EVENT, removed));
            expect(screen, "");
        }
    }

    @Test public void reconnectChecksTheVisibleMessageIfNewArrivalsShiftedThePage() {
        counts = "{\"👍\":1}";
        try (var screen = launch()) {
            expect(screen, "👍 1");
            shifted = true;
            counts = "{\"😮\":2}";
            screen.onActivity(ChatActivity::onChatConnected);
            expect(screen, "😮 2");
            assertEquals(1, detailRequests());
        }
    }

    @Test public void newerSocketSnapshotWinsOverDelayedRestAndReplayedCreation() throws Exception {
        ChatReactionState state = new ChatReactionState();
        long version = state.nextVersion();
        JSONObject removed = event("17", "2", null, "{}");
        JSONObject old = event("17", "3", "👍", "{\"👍\":2}");
        assertTrue(state.update(old, version));
        assertFalse(state.update(old, state.nextVersion()));
        assertTrue(state.update(removed, state.nextVersion()));
        state.seed(old);
        assertFalse(state.update(old, version));
        assertEquals("", state.label(Long.parseLong(ID)));
        assertFalse(state.update(event("17", "3", "👍", "{\"👍\":-2}"), state.nextVersion()));
        assertTrue(state.update(old, state.nextVersion()));
        assertEquals("👍 2", state.label(Long.parseLong(ID)));
    }

    @Test public void reactionRequestsRejectBadIdsAndWrongStatus() throws Exception {
        ChatData data = new ChatData(URI.create("https://example.invalid"), () -> "fixture",
                new OkHttpClient.Builder().addInterceptor(chain -> response(chain.request(), 200, "{}")).build());
        assertThrows(IllegalArgumentException.class, () -> data.changeReaction(-1, "👍"));
        assertThrows(IllegalArgumentException.class, () -> data.changeReaction(10, " "));
        assertThrows(IllegalArgumentException.class, () -> data.getReactions(0, null));
        assertThrows(IOException.class, () -> data.changeReaction(10, "👍"));
        assertThrows(IOException.class, () -> data.changeReaction(10, null));
    }

    private static JSONObject event(String room, String user, String emoji, String summary) throws Exception {
        return new JSONObject().put("conversationId", room).put("messageId", ID).put("userId", user)
                .put("emoji", emoji == null ? JSONObject.NULL : emoji)
                .put("reactionSummary", new JSONObject(summary));
    }

    private long detailRequests() {
        return requests.stream().filter(r -> r.url().encodedPath().equals(MESSAGE)).count();
    }

    private static List<String> people() {
        for (View root : WindowInspector.getGlobalWindowViews()) {
            ListView list = root.findViewById(R.id.chatReactionPeople);
            if (list != null && list.isShown()) {
                var labels = new java.util.ArrayList<String>();
                for (int i = 0; i < list.getCount(); i++) labels.add(list.getItemAtPosition(i).toString());
                return labels;
            }
        }
        return List.of();
    }

    private static void openMenu(ActivityScenario<ChatConversationActivity> screen) {
        await(screen, "message menu", host -> {
            View bubble = host.findViewById(R.id.chatMessageBubble);
            if (bubble == null || !bubble.isShown()) return false;
            assertTrue(host.<TextView>findViewById(R.id.chatForwardedBy).getText().toString().contains("Mai"));
            return bubble.performLongClick();
        });
        await(screen, "menu ready for touch", host -> ChatMenuReady.forTouch());
    }

    private void expect(ActivityScenario<ChatConversationActivity> screen, String expected) {
        await(screen, "summary " + expected, host -> {
            RecyclerView list = host.findViewById(R.id.chatMessagesList);
            TextView label = host.findViewById(R.id.chatMessageReactions);
            if (list.hasPendingAdapterUpdates() || label == null || !expected.contentEquals(label.getText())) return false;
            assertEquals(1, list.getAdapter().getItemCount());
            if (label.isShown() != !expected.isEmpty() || list.isLayoutRequested() || label.isLayoutRequested()
                    && !expected.isEmpty()) return false;
            View bubble = host.findViewById(R.id.chatMessageBubble);
            View metadata = host.findViewById(R.id.chatMessageMetadata);
            float dp = host.getResources().getDisplayMetrics().density;
            if (expected.isEmpty()) {
                assertEquals(bubble.getBottom() + 6 * dp, metadata.getTop(), 1f);
                assertNull(host.findViewById(R.id.chatMessageCluster).getTouchDelegate());
            } else {
                assertTrue(label.getTop() < bubble.getBottom());
                assertTrue(label.getTop() >= bubble.getBottom() - bubble.getPaddingBottom());
                assertTrue(label.getBottom() <= metadata.getTop());
                boolean right = own != (bubble.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
                int inset = right ? bubble.getRight() - label.getRight() : label.getLeft() - bubble.getLeft();
                assertEquals(6 * dp, inset, 1f);
                assertTrue(host.findViewById(R.id.chatMessageCluster).getTouchDelegate() != null);
            }
            return true;
        });
    }

    private static void await(ActivityScenario<ChatConversationActivity> screen, String step,
                              Predicate<ChatConversationActivity> ready) {
        long end = SystemClock.uptimeMillis() + 15_000;
        AtomicBoolean done = new AtomicBoolean();
        while (SystemClock.uptimeMillis() < end) {
            screen.onActivity(host -> done.set(ready.test(host)));
            if (done.get()) return;
            SystemClock.sleep(40);
        }
        fail("Timed out waiting for " + step);
    }

    private ActivityScenario<ChatConversationActivity> launch() {
        var runner = InstrumentationRegistry.getInstrumentation();
        Context context = new ContextWrapper(runner.getTargetContext().getApplicationContext()) {
            @Override public void startActivity(Intent intent) {}
        };
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> fixture(chain.request())).build();
        runner.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"),
                2, () -> "fixture", List.of(), offline));
        Intent intent = group ? new Intent(context, GroupConversationActivity.class).putExtra("chat_id", "17")
                : ChatConversationActivity.intent(context, 17, 0);
        return ActivityScenario.launch(intent);
    }

    private Response fixture(Request request) throws IOException {
        requests.add(request);
        String path = request.url().encodedPath();
        if (path.equals(ROOM)) {
            return response(request, 200, "{\"conversationId\":\"17\",\"name\":\"Test\",\"type\":\""
                    + (group ? "GROUP" : "DIRECT") + "\",\"members\":[{\"userId\":\"2\",\"lastReadMessageId\":\""
                    + ID + "\"},{\"userId\":\"3\"}]}");
        }
        String message = "{" + BASE + counts + "}";
        if (own) message = message.replace("\"userId\":\"3\"", "\"userId\":\"2\"")
                .replace("\"forwardedFrom\":{\"senderName\":\"Mai\"},", "");
        if (path.equals(ROOM + "/messages")) {
            if (shifted) message = message.replace(ID, "9007199254740994");
            return response(request, 200, request.url().queryParameter("after") == null
                    ? "{\"items\":[" + message + "],\"syncCursor\":\"s1\",\"hasMore\":false}"
                    : "{\"items\":[],\"hasMore\":false}");
        }
        if (path.equals(MESSAGE)) return response(request, 200, message);
        if (path.equals(MESSAGE + "/reactions/me")) {
            if (request.method().equals("PUT")) {
                try {
                    counts = new JSONObject().put(payload(request).getString("emoji"), 1).toString();
                    writing.countDown();
                    if (!release.await(12, TimeUnit.SECONDS)) throw new IOException("Timeout");
                } catch (Exception failure) {
                    throw new IOException(failure);
                }
            } else if (request.method().equals("DELETE")) counts = "{}";
            else throw new IOException("Unexpected method");
            return response(request, 204, "");
        }
        if (path.equals(MESSAGE + "/reactions")) {
            boolean more = request.url().queryParameter("cursor") == null;
            String user = more ? "\"3\",\"displayName\":\"Lan\"" : "\"4\",\"displayName\":\"Huy\"";
            return response(request, 200, "{\"items\":[{\"userId\":" + user + ",\"emoji\":\"👍\"}],"
                    + (more ? "\"nextCursor\":\"" + CURSOR + "\"," : "") + "\"hasMore\":" + more + "}");
        }
        throw new IOException("Unexpected local request " + path);
    }

    private static JSONObject payload(Request request) throws Exception {
        Buffer buffer = new Buffer();
        request.body().writeTo(buffer);
        return new JSONObject(buffer.readUtf8());
    }

    private static Response response(Request request, int status, String body) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status)
                .message("fixture").body(ResponseBody.create(body, null)).build();
    }
}
