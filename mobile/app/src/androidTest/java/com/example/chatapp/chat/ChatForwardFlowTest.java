package com.example.chatapp.chat;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.view.inspector.WindowInspector;
import android.widget.ListView;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class ChatForwardFlowTest {
    private static final URI ORIGIN = URI.create("https://example.invalid");
    private static final String ROOMS = "/api/v1/conversations";
    private static final String FORWARD = "/api/v1/messages/71/forwards";
    private static final String GROUP = "9007199254740993";
    private static final String CURSOR = "next +%/=";
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final List<String> bodies = new CopyOnWriteArrayList<>();
    private final OkHttpClient offline = new OkHttpClient.Builder()
            .addInterceptor(chain -> fixture(chain.request())).build();
    private int status = 201;

    @After public void clearSession() {
        runner.runOnMainSync(ChatActivity::clearSession);
    }

    @Test public void targetsAndSameRequestSurviveFailureAndRotation() throws Exception {
        status = 503;
        Context context = new ContextWrapper(runner.getTargetContext().getApplicationContext()) {
            @Override public void startActivity(Intent intent) {}
        };
        runner.runOnMainSync(() -> ChatActivity.open(context, ORIGIN, 2, () -> "fixture", List.of(), offline));
        try (ActivityScenario<ChatConversationActivity> screen =
                     ActivityScenario.launch(ChatConversationActivity.intent(context, 17, 0))) {
            await(screen, host -> {
                View bubble = host.findViewById(R.id.chatMessageBubble);
                return bubble != null && bubble.isShown() && bubble.performLongClick();
            });
            onView(withText(R.string.chat_message_forward)).inRoot(isDialog()).perform(click());
            await(screen, host -> {
                View window = picker();
                if (window == null || targets(window).getCount() != 1) return false;
                assertFalse(window.findViewById(android.R.id.button1).isEnabled());
                return window.findViewById(android.R.id.button3).performClick();
            });
            await(screen, host -> {
                View window = picker();
                if (window == null || targets(window).getCount() != 6) return false;
                ListView list = targets(window);
                for (int i = 1; i <= 5; i++) list.performItemClick(null, i, i);
                list.performItemClick(null, 0, 0);
                assertFalse(list.isItemChecked(0));
                assertEquals(5, list.getCheckedItemCount());
                for (int i = 2; i <= 5; i++) list.performItemClick(null, i, i);
                list.performItemClick(null, 0, 0);
                View send = window.findViewById(android.R.id.button1);
                assertTrue(send.isEnabled());
                send.performClick();
                send.performClick();
                return true;
            });
            await(screen, host -> retryVisible(host));
            screen.recreate();
            status = 200;
            await(screen, host -> {
                if (!retryVisible(host)) return false;
                View window = picker();
                assertTrue(targets(window).isItemChecked(0) && targets(window).isItemChecked(1));
                assertFalse(targets(window).isEnabled());
                return window.findViewById(android.R.id.button1).performClick();
            });
            await(screen, host -> picker() == null && bodies.size() == 2);
        }
        assertEquals(2, bodies.size());
        assertEquals(bodies.get(0), bodies.get(1));
        JSONObject body = new JSONObject(bodies.get(0));
        assertEquals(2, body.length());
        UUID.fromString(body.getString("clientRequestId"));
        assertEquals(new JSONArray(List.of(GROUP, "12")).toString(), body.getJSONArray("conversationIds").toString());
        int pages = 0;
        for (Request request : requests) {
            assertEquals("Bearer fixture", request.header("Authorization"));
            String path = request.url().encodedPath();
            if (ROOMS.equals(path)) {
                assertEquals("GET", request.method());
                assertEquals(pages++ == 0 ? null : CURSOR, request.url().queryParameter("cursor"));
            } else if ("POST".equals(request.method())) assertEquals(FORWARD, path);
            else if ("/api/v1/friend-activity".equals(path)) {
                assertEquals("GET", request.method());
                assertEquals("3", request.url().queryParameter("peer"));
                assertEquals("received", request.url().queryParameter("view"));
            } else assertTrue(path, path.startsWith(ROOMS + "/17"));
        }
        assertEquals(2, pages);
    }

    @Test public void validatesDestinationsCreationReplayAndConflict() throws Exception {
        ChatData data = new ChatData(ORIGIN, () -> "fixture", offline);
        String id = UUID.randomUUID().toString();
        List<String> targets = List.of(GROUP, "12");
        for (List<String> invalid : List.of(List.<String>of(), List.of("12", "12"), List.of("03"),
                List.of("1", "2", "3", "4", "5", "6"))) {
            assertThrows(IllegalArgumentException.class, () -> data.forward(71, id, invalid));
        }
        assertTrue(requests.isEmpty());
        JSONObject result = data.forward(71, id, targets);
        ChatForwardModel.validate(result, targets, 2);
        assertThrows(JSONException.class, () -> ChatForwardModel.validate(result, targets, 3));
        assertThrows(JSONException.class, () -> ChatForwardModel.validate(result, List.of("12", GROUP), 2));
        status = 409;
        ChatData.ApiError conflict = assertThrows(ChatData.ApiError.class,
                () -> data.forward(71, id, List.of("12")));
        assertEquals("CONFLICT", conflict.code);
        assertEquals(2, bodies.size());
    }

    private static ListView targets(View window) {
        return window.findViewById(R.id.chatForwardTargets);
    }

    private static View picker() {
        for (View window : WindowInspector.getGlobalWindowViews()) {
            if (window.isShown() && targets(window) != null) return window;
        }
        return null;
    }

    private static boolean retryVisible(Context host) {
        View window = picker();
        return window != null && host.getString(R.string.chat_retry)
                .contentEquals(window.<TextView>findViewById(android.R.id.button1).getText());
    }

    private static void await(ActivityScenario<ChatConversationActivity> screen,
                              Predicate<ChatConversationActivity> predicate) {
        long deadline = SystemClock.uptimeMillis() + 15_000;
        AtomicBoolean done = new AtomicBoolean();
        while (SystemClock.uptimeMillis() < deadline) {
            screen.onActivity(activity -> done.set(predicate.test(activity)));
            if (done.get()) return;
            SystemClock.sleep(30);
        }
        fail("Timed out waiting for forward UI");
    }

    private Response fixture(Request request) throws IOException {
        requests.add(request);
        int code = 200;
        String json;
        switch (request.url().encodedPath()) {
            case "/api/v1/friend-activity":
            case ROOMS + "/17/call-history":
                json = "{\"items\":[],\"hasMore\":false}";
                break;
            case ROOMS + "/17":
                json = "{\"conversationId\":\"17\",\"type\":\"DIRECT\",\"name\":\"Room\","
                        + "\"members\":[{\"userId\":\"2\",\"lastReadMessageId\":\"71\"},{\"userId\":\"3\"}]}";
                break;
            case ROOMS + "/17/messages":
                json = request.url().queryParameter("after") == null
                        ? "{\"items\":[{\"messageId\":\"71\",\"conversationId\":\"17\",\"type\":\"TEXT\","
                        + "\"text\":\"Hello\",\"sender\":{\"userId\":\"3\",\"displayName\":\"Lan\"},"
                        + "\"createdAt\":\"2026-12-17T18:15:45Z\"}],\"syncCursor\":\"s71\",\"hasMore\":false}"
                        : "{\"items\":[],\"hasMore\":false}";
                break;
            case ROOMS:
                json = request.url().queryParameter("cursor") == null
                        ? "{\"items\":[" + room("12", "DIRECT") + "],\"nextCursor\":\"" + CURSOR + "\",\"hasMore\":true}"
                        : "{\"items\":[" + room(GROUP, "GROUP") + "," + room("13", "GROUP") + ","
                        + room("14", "DIRECT") + "," + room("15", "DIRECT") + "," + room("16", "GROUP")
                        + "],\"hasMore\":false}";
                break;
            case FORWARD:
                Buffer buffer = new Buffer();
                request.body().writeTo(buffer);
                bodies.add(buffer.readUtf8());
                code = status;
                json = code == 409 ? "{\"error\":{\"code\":\"CONFLICT\"}}"
                        : "{\"items\":[" + receipt("81", GROUP) + "," + receipt("82", "12") + "],\"hasMore\":false}";
                break;
            default: throw new IOException("Unexpected test request");
        }
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body(ResponseBody.create(json, null)).build();
    }

    private static String room(String id, String type) {
        return "{\"conversationId\":\"" + id + "\",\"type\":\"" + type + "\",\"name\":\"Room " + id
                + "\",\"unreadCount\":0}";
    }

    private static String receipt(String id, String room) {
        return "{\"messageId\":\"" + id + "\",\"conversationId\":\"" + room + "\",\"sender\":{\"userId\":\"2\"},"
                + "\"forwardedFrom\":{\"senderName\":\"Lan\",\"originalCreatedAt\":\"2026-12-17T18:15:45Z\"}}";
    }
}
