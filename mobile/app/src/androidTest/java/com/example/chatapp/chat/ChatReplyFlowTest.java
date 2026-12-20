package com.example.chatapp.chat;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import androidx.recyclerview.widget.LinearLayoutManager;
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
public class ChatReplyFlowTest {
    private static final String ROOM = "/api/v1/conversations/17";
    private static final String MESSAGES = ROOM + "/messages";
    private static final String BEFORE = "older+/=";
    private static final String REPLY = "A reply to the latest message";
    private static final String DRAFT = "Still writing";
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private volatile JSONObject saved;

    @After public void clearSession() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(ChatActivity::clearSession);
    }

    @Test public void directReplyAndOlderQuote() throws Exception {
        exercise(false);
    }

    @Test public void groupReplyAndOlderQuote() throws Exception {
        exercise(true);
    }

    private void exercise(boolean group) throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Context context = new ContextWrapper(instrumentation.getTargetContext().getApplicationContext()) {
            @Override public void startActivity(Intent intent) {} // Launch the room directly.
        };
        OkHttpClient offline = fixtures(group);
        instrumentation.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"),
                2, () -> "fixture", List.of(), offline));
        Intent launch = group ? new Intent(context, GroupConversationActivity.class).putExtra("chat_id", "17")
                : ChatConversationActivity.intent(context, 17, 0);
        int listId = R.id.chatMessagesList;
        int inputId = R.id.chatMessageInput;
        int sendId = R.id.chatSendButton;
        try (ActivityScenario<ChatConversationActivity> screen = ActivityScenario.launch(launch)) {
            // 60 is a reply to 22. Long-pressing 60 should target 60 itself.
            await(screen, "latest message", activity -> {
                RecyclerView list = activity.findViewById(listId);
                View latest = visibleRow(list, 60);
                if (latest == null || !activity.findViewById(sendId).isEnabled()) return false;
                assertEquals(RecyclerView.NO_POSITION, ((MessageAdapter) list.getAdapter()).positionOf(22));
                EditText composer = activity.findViewById(inputId);
                composer.setShowSoftInputOnFocus(false);
                composer.setText(REPLY);
                assertTrue(latest.findViewById(R.id.chatMessageBubble).performLongClick());
                return true;
            });
            await(screen, "menu ready for touch", host -> ChatMenuReady.forTouch());
            onView(withText(R.string.chat_message_reply)).inRoot(isDialog()).perform(click());
            await(screen, "reply preview", activity -> {
                if (!activity.findViewById(R.id.chatReplyPanel).isShown()) return false;
                assertFalse(activity.findViewById(R.id.chatRecordButton).isEnabled());
                assertFalse(activity.findViewById(R.id.chatPhotoButton).isEnabled());
                assertFalse(activity.findViewById(R.id.chatAttachButton).isEnabled());
                assertTrue(activity.<TextView>findViewById(R.id.chatReplySender).getText().toString().contains("Lan"));
                assertEquals("Row 60", activity.<TextView>findViewById(R.id.chatReplyPreview).getText().toString());
                assertTrue(activity.findViewById(R.id.chatReplyCancel).performClick());
                return true;
            });
            await(screen, "cancel without losing the draft", activity -> {
                View latest = visibleRow(activity.findViewById(listId), 60);
                if (latest == null || activity.findViewById(R.id.chatReplyPanel).isShown()) return false;
                assertTrue(activity.findViewById(R.id.chatRecordButton).isEnabled());
                assertTrue(activity.findViewById(R.id.chatPhotoButton).isEnabled());
                assertTrue(activity.findViewById(R.id.chatAttachButton).isEnabled());
                assertEquals(REPLY, activity.<EditText>findViewById(inputId).getText().toString());
                assertTrue(latest.findViewById(R.id.chatMessageBubble).performLongClick());
                return true;
            });
            await(screen, "menu ready for touch", host -> ChatMenuReady.forTouch());
            onView(withText(R.string.chat_message_reply)).inRoot(isDialog()).perform(click());
            if (!group) screen.recreate();
            await(screen, "send selected reply", activity -> {
                if (!activity.findViewById(R.id.chatReplyPanel).isShown()
                        || !activity.findViewById(sendId).isEnabled()) return false;
                assertEquals("Row 60", activity.<TextView>findViewById(R.id.chatReplyPreview).getText().toString());
                assertEquals(REPLY, activity.<EditText>findViewById(inputId).getText().toString());
                assertTrue(activity.findViewById(sendId).performClick());
                return true;
            });
            await(screen, "confirmed reply and server quote", activity -> {
                RecyclerView list = activity.findViewById(listId);
                View sent = visibleRow(list, 61);
                if (sent == null) return false;
                assertFalse(activity.findViewById(R.id.chatReplyPanel).isShown());
                assertTrue(sent.findViewById(R.id.chatMessageQuote).isShown());
                assertEquals("Lan updated", text(sent, R.id.chatQuoteSender));
                assertEquals("Row 60", text(sent, R.id.chatQuotePreview));
                assertEquals(REPLY, text(sent, R.id.chatMessageText));
                EditText composer = activity.findViewById(inputId);
                assertEquals("", composer.getText().toString());
                composer.setText(DRAFT);
                assertTrue(sent.findViewById(R.id.chatMessageQuote).performClick());
                return true;
            });
            await(screen, "quote from server history", activity -> {
                View latest = visibleRow(activity.findViewById(listId), 60);
                if (latest == null) return false;
                assertEquals("Row 22", text(latest, R.id.chatQuotePreview));
                assertTrue(latest.findViewById(R.id.chatMessageQuote).performClick());
                return true;
            });
            await(screen, "original on the older history page", activity -> {
                RecyclerView list = activity.findViewById(listId);
                View original = visibleRow(list, 22);
                if (original == null) return false;
                assertEquals("Row 22", text(original, R.id.chatMessageText));
                assertEquals(61, list.getAdapter().getItemCount());
                assertEquals(DRAFT, activity.<EditText>findViewById(inputId).getText().toString());
                return true;
            });
        }
        verifyRequests();
    }

    private static String text(View row, int id) {
        return row.<TextView>findViewById(id).getText().toString();
    }

    private static View visibleRow(RecyclerView list, long id) {
        if (!list.isShown() || list.hasPendingAdapterUpdates()) return null;
        MessageAdapter adapter = (MessageAdapter) list.getAdapter();
        int position = adapter.positionOf(id);
        LinearLayoutManager layout = (LinearLayoutManager) list.getLayoutManager();
        if (position == RecyclerView.NO_POSITION || position < layout.findFirstVisibleItemPosition()
                || position > layout.findLastVisibleItemPosition()) return null;
        RecyclerView.ViewHolder holder = list.findViewHolderForAdapterPosition(position);
        if (holder == null || holder.getBindingAdapterPosition() != position) return null;
        assertEquals(id, adapter.messageIdAt(position));
        return holder.itemView;
    }

    private static void await(ActivityScenario<ChatConversationActivity> screen, String step,
                              Predicate<ChatConversationActivity> ready) {
        long deadline = SystemClock.uptimeMillis() + 30_000;
        AtomicBoolean done = new AtomicBoolean();
        while (SystemClock.uptimeMillis() < deadline) {
            screen.onActivity(activity -> done.set(ready.test(activity)));
            if (done.get()) return;
            SystemClock.sleep(40);
        }
        fail("Timed out waiting for " + step);
    }

    private void verifyRequests() throws Exception {
        int posts = 0, older = 0;
        for (Request request : requests) {
            assertEquals("example.invalid", request.url().host());
            String path = request.url().encodedPath();
            if ("POST".equals(request.method())) {
                posts++;
                assertEquals(MESSAGES, path);
                JSONObject body = payload(request);
                assertEquals(60L, body.getLong("replyToMessageId"));
                assertEquals(REPLY, body.getString("text"));
                assertEquals("TEXT", body.getString("type"));
                assertEquals(0, body.getJSONArray("attachmentIds").length());
                assertFalse(body.has("replyTo"));
            } else if (request.url().queryParameter("before") != null) {
                older++;
                assertEquals("GET", request.method());
                assertEquals(MESSAGES, path);
                assertEquals(BEFORE, request.url().queryParameter("before"));
                assertNull(request.url().queryParameter("after"));
            }
        }
        assertEquals(1, posts);
        assertEquals(1, older);
    }

    private OkHttpClient fixtures(boolean group) throws JSONException {
        JSONObject detail = new JSONObject().put("conversationId", "17").put("name", "Fixture")
                .put("type", group ? "GROUP" : "DIRECT").put("members", new JSONArray()
                        .put(new JSONObject().put("userId", "2").put("lastReadMessageId", "60"))
                        .put(new JSONObject().put("userId", "3")));
        String latest = page(60, 31).put("hasMore", true).put("nextCursor", BEFORE).toString();
        String older = page(30, 1).toString();
        String empty = page(0, 1).toString();
        // The interceptor answers every request locally. The non-JWT fixture also disables /ws.
        return new OkHttpClient.Builder().addInterceptor(chain -> {
            Request request = chain.request();
            requests.add(request);
            String path = request.url().encodedPath();
            int status = 200;
            String body = null;
            try {
                if ("GET".equals(request.method()) && ROOM.equals(path)) {
                    body = detail.toString();
                } else if ("GET".equals(request.method()) && MESSAGES.equals(path)) {
                    String before = request.url().queryParameter("before");
                    String after = request.url().queryParameter("after");
                    if (BEFORE.equals(before)) body = older;
                    else if ("sync60".equals(after) && saved != null) {
                        body = page(0, 1).put("items", new JSONArray().put(saved))
                                .put("syncCursor", "sync61").toString();
                    } else if ("sync60".equals(after) || "sync61".equals(after)) body = empty;
                    else if (before == null && after == null) body = latest;
                } else if ("POST".equals(request.method()) && MESSAGES.equals(path)) {
                    JSONObject input = payload(request);
                    saved = message(61).put("sender", sender("2", "Me"))
                            .put("clientMessageId", input.getString("clientMessageId"))
                            .put("text", input.getString("text"))
                            .put("replyTo", quote(input.getLong("replyToMessageId"), "Lan updated"));
                    body = saved.toString();
                    status = 201;
                } else if ("PUT".equals(request.method()) && (ROOM + "/read").equals(path)) {
                    status = 204;
                    body = "";
                }
            } catch (JSONException invalid) {
                throw new IOException(invalid);
            }
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(body == null ? 400 : status).message("fixture")
                    .body(ResponseBody.create(body == null ? "{}" : body, null)).build();
        }).build();
    }

    private static JSONObject payload(Request request) throws IOException, JSONException {
        Buffer buffer = new Buffer();
        request.body().writeTo(buffer);
        return new JSONObject(buffer.readUtf8());
    }

    private static JSONObject page(int newest, int oldest) throws JSONException {
        JSONArray items = new JSONArray();
        for (int id = newest; id >= oldest; id--) items.put(message(id));
        return new JSONObject().put("items", items).put("hasMore", false).put("nextCursor", JSONObject.NULL)
                .put("syncCursor", newest == 0 ? JSONObject.NULL : "sync" + newest);
    }

    private static JSONObject message(int id) throws JSONException {
        JSONObject item = new JSONObject().put("conversationId", "17").put("messageId", Integer.toString(id))
                .put("sender", sender("3", "Lan")).put("type", "TEXT").put("text", "Row " + id)
                .put("attachments", new JSONArray()).put("createdAt", "2026-12-17T18:15:45Z");
        if (id == 60) item.put("replyTo", quote(22, "Lan"));
        return item;
    }

    private static JSONObject sender(String id, String name) throws JSONException {
        return new JSONObject().put("userId", id).put("displayName", name);
    }

    private static JSONObject quote(long id, String name) throws JSONException {
        return new JSONObject().put("messageId", Long.toString(id)).put("senderName", name).put("preview", "Row " + id);
    }
}
