package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.SystemClock;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import com.example.chatapp.group.GroupConversationActivity;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class ChatGroupAnchorTest {
    private static final long TARGET = 9007199254740993L;
    private static final String BEFORE = "older +%/=";
    private static final String ROOM = "/api/v1/conversations/17";
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final Context app = new ContextWrapper(runner.getTargetContext().getApplicationContext()) {
        @Override public void startActivity(Intent intent) {}
    };
    private final CountDownLatch fetchingOlder = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger olderRequests = new AtomicInteger();

    @Before public void login() throws JSONException {
        String latest = page(TARGET + 45, true);
        String older = page(TARGET + 15, false);
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            Request request = chain.request();
            if (!"GET".equals(request.method()) || !"example.invalid".equals(request.url().host())
                    || !"Bearer fixture".equals(request.header("Authorization"))) throw new IOException("Wrong session");
            String body;
            switch (request.url().encodedPath()) {
                case "/api/v1/conversations":
                    body = "{\"items\":[],\"hasMore\":false}";
                    break;
                case ROOM:
                    body = "{\"conversationId\":\"17\",\"type\":\"GROUP\",\"name\":\"Team\",\"members\":["
                            + "{\"userId\":\"2\",\"lastReadMessageId\":\"" + (TARGET + 45) + "\"},{\"userId\":\"3\"}]}";
                    break;
                case ROOM + "/messages":
                    String before = request.url().queryParameter("before");
                    if (request.url().queryParameter("after") != null) throw new IOException("Unexpected sync");
                    if (before == null) {
                        body = latest;
                    } else {
                        if (!BEFORE.equals(before)) throw new IOException("Wrong history cursor");
                        if (olderRequests.incrementAndGet() == 1) {
                            fetchingOlder.countDown();
                            try {
                                if (!release.await(30, TimeUnit.SECONDS)) throw new IOException("No recreation");
                            } catch (InterruptedException destroyed) {
                                throw new IOException(destroyed);
                            }
                        }
                        body = older;
                    }
                    break;
                default: throw new IOException("Unexpected route " + request.url().encodedPath());
            }
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(200).message("fixture").body(ResponseBody.create(body, null)).build();
        }).build();
        runner.runOnMainSync(() -> ChatActivity.open(app, URI.create("https://example.invalid"),
                2, () -> "fixture", List.of(), offline));
    }

    @After public void logout() {
        release.countDown();
        runner.runOnMainSync(ChatActivity::clearSession);
    }

    @Test public void directoryKeepsNotificationIdsForBothRoomTypesAndSkipsAnchorForNormalGroup() {
        List<Intent> routes = new ArrayList<>();
        Instrumentation.ActivityMonitor capture = new Instrumentation.ActivityMonitor() {
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                routes.add(intent);
                return new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null);
            }
        };
        try (ActivityScenario<ChatListActivity> list = ActivityScenario.launch(new Intent(app, ChatListActivity.class))) {
            runner.addMonitor(capture);
            try {
                list.onActivity(host -> {
                    host.openConversation(17, TARGET, ConversationRow.Type.GROUP);
                    host.openConversation(18, TARGET, ConversationRow.Type.DIRECT);
                    host.openConversation(19, 0, ConversationRow.Type.GROUP);
                });
            } finally {
                runner.removeMonitor(capture);
            }
        }
        assertEquals(3, routes.size());
        assertEquals(GroupConversationActivity.class.getName(), routes.get(0).getComponent().getClassName());
        assertEquals("17", routes.get(0).getStringExtra("chat_id"));
        assertEquals(TARGET, routes.get(0).getLongExtra("messageId", 0));
        assertEquals(ChatConversationActivity.class.getName(), routes.get(1).getComponent().getClassName());
        assertEquals(18, routes.get(1).getLongExtra("conversationId", 0));
        assertEquals(TARGET, routes.get(1).getLongExtra("messageId", 0));
        assertEquals("19", routes.get(2).getStringExtra("chat_id"));
        assertFalse(routes.get(2).hasExtra("messageId"));
    }

    @Test public void groupSeeksOlderMessageAcrossRecreationUsingTheServerCursor() throws Exception {
        try (ActivityScenario<GroupConversationActivity> room =
                     ActivityScenario.launch(GroupConversationActivity.intent(app, 17, TARGET))) {
            assertTrue("Never requested the target page", fetchingOlder.await(20, TimeUnit.SECONDS));
            room.recreate();
            release.countDown();
            long deadline = SystemClock.uptimeMillis() + 20_000;
            AtomicBoolean visible = new AtomicBoolean();
            while (SystemClock.uptimeMillis() < deadline) {
                room.onActivity(host -> {
                    RecyclerView list = host.findViewById(R.id.groupMessagesRecycler);
                    if (!list.isShown() || list.hasPendingAdapterUpdates()) return;
                    MessageAdapter rows = (MessageAdapter) list.getAdapter();
                    LinearLayoutManager layout = (LinearLayoutManager) list.getLayoutManager();
                    int position = rows.positionOf(TARGET);
                    if (position < 0 || position < layout.findFirstVisibleItemPosition()
                            || position > layout.findLastVisibleItemPosition()) return;
                    assertEquals(60, rows.getItemCount());
                    assertEquals(TARGET, rows.messageIdAt(position));
                    visible.set(true);
                });
                if (visible.get()) {
                    assertEquals(2, olderRequests.get());
                    return;
                }
                SystemClock.sleep(40);
            }
            fail("Target group message is not visible after recreation");
        }
    }

    private static String page(long newest, boolean hasMore) throws JSONException {
        JSONArray items = new JSONArray();
        for (long id = newest; id > newest - 30; id--) {
            items.put(new JSONObject().put("conversationId", "17").put("messageId", Long.toString(id))
                    .put("type", "TEXT").put("text", "Row " + id)
                    .put("sender", new JSONObject().put("userId", "3").put("displayName", "Lan"))
                    .put("createdAt", "2026-12-17T18:15:45Z"));
        }
        return new JSONObject().put("items", items).put("syncCursor", "sync-" + newest)
                .put("hasMore", hasMore).put("nextCursor", hasMore ? BEFORE : JSONObject.NULL).toString();
    }
}
