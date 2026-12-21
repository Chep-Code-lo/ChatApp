package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.fail;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import com.example.chatapp.R;
import com.example.chatapp.group.GroupConversationActivity;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import okhttp3.HttpUrl;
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
public class ChatSearchFlowTest {
    private static final String ROOM = "/api/v1/conversations/17";
    private static final String HISTORY = ROOM + "/messages";
    private static final String SEARCH = HISTORY + "/search";
    private static final String PEOPLE = "/api/v1/users/search";
    private static final String DIRECT = "/api/v1/conversations/direct";
    private static final String BEFORE = "older+/=";
    private static final String NEXT = "search+/=%";
    private static final String KEYWORD = "needle + 100%";
    private static final String DRAFT = "Unsent draft";
    private static final int TARGET = 22;
    private final Instrumentation instrumentation = InstrumentationRegistry.getInstrumentation();
    private final List<Request> requests = new CopyOnWriteArrayList<>();

    @After public void clearSession() {
        instrumentation.runOnMainSync(ChatActivity::clearSession);
    }

    @Test public void favoriteOnNextPageIsFoundAndRemovedGroupDisappears() throws Exception {
        Context context = new ContextWrapper(instrumentation.getTargetContext().getApplicationContext()) {
            @Override public void startActivity(Intent intent) {}
        };
        long fixtureUser = 894712336L;
        String key = ConversationRow.key(ChatDirectoryQuery.Source.CONVERSATIONS, 42, 0);
        var favorites = context.getSharedPreferences("favorites." + fixtureUser, Context.MODE_PRIVATE);
        boolean existing = favorites.contains(key);
        favorites.edit().putBoolean(key, true).apply();
        String first = summary("DIRECT", "17", 2);
        String second = summary("GROUP", "42", 0);
        var removed = new java.util.concurrent.atomic.AtomicBoolean();
        String empty = new JSONObject().put("items", new JSONArray()).put("hasMore", false).toString();
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            HttpUrl url = chain.request().url();
            boolean detail = url.encodedPath().endsWith("/conversations/42");
            String data = url.encodedPath().endsWith("/friends") ? empty
                    : url.queryParameter("cursor") == null ? first : removed.get() ? empty : second;
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(detail ? 404 : 200).message("fixture").body(ResponseBody.create(data, null)).build();
        }).build();
        instrumentation.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"),
                fixtureUser, () -> "fixture", List.of(), offline));
        try (ActivityScenario<ChatListActivity> screen =
                     ActivityScenario.launch(new Intent(context, ChatListActivity.class))) {
            await(ChatListActivity.class, "first page", host -> {
                RecyclerView list = host.findViewById(R.id.chatSearchList);
                return list.getAdapter().getItemCount() == 1 && host.findViewById(R.id.filterFavorites).performClick();
            });
            await(ChatListActivity.class, "favorite from second page", host -> {
                RecyclerView list = host.findViewById(R.id.chatSearchList);
                var rows = ((ConversationAdapter) list.getAdapter()).getCurrentList();
                return rows.size() == 1 && rows.get(0).id == 42 && !host.findViewById(R.id.chatSearchEmpty).isShown();
            });
            JSONObject event = new JSONObject().put("userId", fixtureUser).put("conversationId", 42);
            removed.set(true);
            screen.onActivity(host -> host.onChatEvent("group.member.removed", event));
            await(ChatListActivity.class, "remove group", host -> {
                RecyclerView list = host.findViewById(R.id.chatSearchList);
                return list.getAdapter().getItemCount() == 0 && host.findViewById(R.id.chatSearchEmpty).isShown();
            });
        } finally {
            if (!existing) favorites.edit().remove(key).apply();
        }
    }

    @Test public void callDirectoryTracksAcceptedAndRemovedFriends() throws Exception {
        Context context = new ContextWrapper(instrumentation.getTargetContext().getApplicationContext()) {
            @Override public void startActivity(Intent intent) {}
        };
        String empty = new JSONObject().put("items", new JSONArray()).put("hasMore", false).toString();
        var page = new java.util.concurrent.atomic.AtomicReference<>(empty);
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain ->
                new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(200).message("fixture").body(ResponseBody.create(page.get(), null)).build()).build();
        instrumentation.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"),
                2, () -> "fixture", List.of(), offline));
        try (ActivityScenario<CallsActivity> screen = ActivityScenario.launch(new Intent(context, CallsActivity.class))) {
            await(CallsActivity.class, "no contacts", host -> host.findViewById(R.id.callEmpty).isShown());
            page.set(person("19", "Contact", "FRIEND", null));
            JSONObject accepted = new JSONObject().put("requestId", 1).put("status", "ACCEPTED");
            screen.onActivity(host -> host.onChatEvent("friend.request.updated", accepted));
            await(CallsActivity.class, "new contact", host ->
                    host.<RecyclerView>findViewById(R.id.callPeople).getAdapter().getItemCount() == 1);
            page.set(empty);
            JSONObject removed = new JSONObject().put("userId", 19);
            screen.onActivity(host -> host.onChatEvent("friend.removed", removed));
            await(CallsActivity.class, "removed contact", host ->
                    host.<RecyclerView>findViewById(R.id.callPeople).getAdapter().getItemCount() == 0
                            && host.findViewById(R.id.callEmpty).isShown());
        }
    }

    @Test public void homeFiltersKeepUnreadTotalAndUseServerFriends() throws Exception {
        Context context = new ContextWrapper(instrumentation.getTargetContext().getApplicationContext()) {
            @Override public void startActivity(Intent intent) {}
        };
        JSONObject page = new JSONObject(summary("GROUP", "42", 3));
        page.getJSONArray("items").put(new JSONObject(summary("DIRECT", "17", 5))
                .getJSONArray("items").getJSONObject(0));
        var contacts = new java.util.concurrent.atomic.AtomicReference<>(person("19", "Contact", "FRIEND", null));
        var directory = new java.util.concurrent.atomic.AtomicReference<>(page.toString());
        JSONObject renamed = page.getJSONArray("items").getJSONObject(0).put("name", "Renamed");
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            String path = chain.request().url().encodedPath();
            String response = path.endsWith("/friends") ? contacts.get()
                    : path.endsWith("/conversations/42") ? renamed.toString() : directory.get();
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("fixture").body(ResponseBody.create(response, null)).build();
        }).build();
        instrumentation.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"),
                2, () -> "fixture", List.of(), offline));
        try (ActivityScenario<ChatListActivity> scenario =
                     ActivityScenario.launch(new Intent(context, ChatListActivity.class))) {
            await(ChatListActivity.class, "unclipped unread count", activity -> {
                android.widget.TextView badge = activity.findViewById(R.id.navUnread);
                if (!badge.isShown() || badge.getWidth() == 0 || badge.isLayoutRequested()) return false;
                android.graphics.Rect bounds = new android.graphics.Rect();
                if (!badge.getGlobalVisibleRect(bounds)) return false;
                assertEquals(badge.getHeight(), bounds.height());
                assertEquals(badge.getWidth(), bounds.width());
                android.graphics.Rect icon = new android.graphics.Rect();
                activity.findViewById(R.id.navChatIcon).getGlobalVisibleRect(icon);
                assertFalse(android.graphics.Rect.intersects(icon, bounds));
                return true;
            });
            await(ChatListActivity.class, "all conversations and unread count", activity -> {
                RecyclerView list = activity.findViewById(R.id.chatSearchList);
                android.view.ViewGroup strip = activity.findViewById(R.id.contactStrip);
                if (!strip.isShown() || strip.getChildCount() != 2) return false;
                if (list.getAdapter().getItemCount() != 2) return false;
                assertEquals("8", activity.<android.widget.TextView>findViewById(R.id.navUnread).getText().toString());
                return activity.findViewById(R.id.filterDirect).performClick();
            });
            await(ChatListActivity.class, "direct conversations", activity -> {
                RecyclerView list = activity.findViewById(R.id.chatSearchList);
                List<ConversationRow> rows = ((ConversationAdapter) list.getAdapter()).getCurrentList();
                if (rows.size() != 1) return false;
                assertEquals(17, rows.get(0).id);
                return activity.findViewById(R.id.filterGroup).performClick();
            });
            directory.set(page.toString());
            scenario.onActivity(host -> host.onChatEvent("group.updated", renamed));
            await(ChatListActivity.class, "renamed group", host -> {
                RecyclerView list = host.findViewById(R.id.chatSearchList);
                List<ConversationRow> rows = ((ConversationAdapter) list.getAdapter()).getCurrentList();
                return rows.size() == 1 && "Renamed".equals(rows.get(0).title);
            });
            contacts.set(new JSONObject().put("items", new JSONArray()).put("hasMore", false).toString());
            JSONObject removed = new JSONObject().put("userId", 19);
            scenario.onActivity(host -> host.onChatEvent("friend.removed", removed));
            await(ChatListActivity.class, "contact removed", host -> {
                android.view.ViewGroup strip = host.findViewById(R.id.contactStrip);
                return strip.isShown() && strip.getChildCount() == 1 && strip.getChildAt(0).isClickable()
                        && host.getString(R.string.quick_friend).contentEquals(
                                strip.<android.widget.TextView>findViewById(R.id.chatContactName).getText());
            });
            scenario.recreate();
            await(ChatListActivity.class, "restored group filter", activity -> {
                RecyclerView list = activity.findViewById(R.id.chatSearchList);
                List<ConversationRow> rows = ((ConversationAdapter) list.getAdapter()).getCurrentList();
                return rows.size() == 1 && rows.get(0).id == 42 && activity.findViewById(R.id.filterGroup).isSelected()
                        && "8".contentEquals(activity.<android.widget.TextView>findViewById(R.id.navUnread).getText());
            });
        }
    }

    @Test public void directSearchReturnsToTheSelectedMessage() throws Exception {
        search(false);
    }

    @Test public void groupSearchReturnsToTheSelectedMessage() throws Exception {
        search(true);
    }

    @Test public void directoryImeFlushesDebounceAndPagesOnlyMatchingConversations() throws Exception {
        Context context = new ContextWrapper(instrumentation.getTargetContext().getApplicationContext()) {
            @Override public void startActivity(Intent intent) {}
        };
        String direct = summary("DIRECT", "17", 5);
        String group = summary("GROUP", "42", 0);
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            requests.add(chain.request());
            boolean first = chain.request().url().queryParameter("cursor") == null;
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("fixture").body(ResponseBody.create(first ? direct : group, null)).build();
        }).build();
        instrumentation.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"),
                2, () -> "fixture", List.of(), offline));
        try (ActivityScenario<ChatSearchActivity> scenario =
                     ActivityScenario.launch(new Intent(context, ChatSearchActivity.class))) {
            scenario.onActivity(activity -> {
                View people = activity.findViewById(R.id.actionButton);
                assertFalse(people.isShown());
                assertFalse(people.hasOnClickListeners());
                EditText input = activity.findViewById(R.id.chatSearchInput);
                input.setText("old");
                input.setText("x");
                input.setText("  " + KEYWORD + "  ");
                input.onEditorAction(EditorInfo.IME_ACTION_SEARCH);
                input.onEditorAction(EditorInfo.IME_ACTION_SEARCH);
            });
            await(ChatSearchActivity.class, "directory cursor", activity -> {
                RecyclerView list = activity.findViewById(R.id.chatSearchList);
                if (list.getAdapter().getItemCount() != 1) return false;
                return activity.findViewById(R.id.chatSearchCount).performClick();
            });
            await(ChatSearchActivity.class, "both conversation types", activity -> {
                RecyclerView list = activity.findViewById(R.id.chatSearchList);
                List<ConversationRow> rows = ((ConversationAdapter) list.getAdapter()).getCurrentList();
                if (rows.size() != 2) return false;
                assertEquals(ConversationRow.Type.DIRECT, rows.get(0).type);
                assertEquals("5", rows.get(0).badge());
                assertEquals(ConversationRow.Type.GROUP, rows.get(1).type);
                assertEquals("", rows.get(1).badge());
                activity.findViewById(R.id.chatSearchClear).performClick();
                assertEquals(0, list.getAdapter().getItemCount());
                return true;
            });
        }
        assertEquals(2, requests.size());
        for (int i = 0; i < requests.size(); i++) {
            HttpUrl url = requests.get(i).url();
            assertEquals("/api/v1/conversations", url.encodedPath());
            assertEquals(KEYWORD, url.queryParameter("keyword"));
            assertEquals(i == 0 ? null : NEXT, url.queryParameter("cursor"));
        }
    }

    @Test public void peopleSearchPagesAndOpensOnlyTheSelectedDirectOnce() throws Exception {
        Context context = new ContextWrapper(instrumentation.getTargetContext().getApplicationContext()) {
            @Override public void startActivity(Intent intent) {}
        };
        OkHttpClient offline = fixtures(false);
        instrumentation.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"),
                2, () -> "fixture", List.of(), offline));
        String phone = "+84901234567";
        Intent launch = new Intent(context, ChatSearchActivity.class).putExtra("searchPeople", true);
        try (ActivityScenario<ChatSearchActivity> scenario = ActivityScenario.launch(launch)) {
            scenario.onActivity(activity -> {
                EditText input = activity.findViewById(R.id.chatSearchInput);
                assertEquals(android.text.InputType.TYPE_CLASS_PHONE, input.getInputType());
                input.setText("09012");
                input.onEditorAction(EditorInfo.IME_ACTION_SEARCH);
                assertEquals(activity.getString(R.string.auth_phone_invalid),
                        activity.<android.widget.TextView>findViewById(R.id.chatSearchCount).getText().toString());
                input.setText(" " + phone + " ");
                input.onEditorAction(EditorInfo.IME_ACTION_SEARCH);
            });
            await(ChatSearchActivity.class, "people cursor", activity -> {
                RecyclerView list = activity.findViewById(R.id.chatSearchList);
                return list.getAdapter().getItemCount() == 1
                        && activity.findViewById(R.id.chatSearchCount).performClick();
            });
            await(ChatSearchActivity.class, "second page of people", activity -> {
                RecyclerView list = activity.findViewById(R.id.chatSearchList);
                RecyclerView.ViewHolder hit = list.findViewHolderForAdapterPosition(1);
                if (hit == null || list.hasPendingAdapterUpdates()) return false;
                ConversationRow selected = ((ConversationAdapter) list.getAdapter()).getCurrentList().get(1);
                assertEquals(ChatDirectoryQuery.Source.USERS, selected.source);
                assertEquals("Lan", selected.title);
                hit.itemView.performClick();
                hit.itemView.performClick();
                return true;
            });
            await(ChatConversationActivity.class, "direct room", activity -> {
                RecyclerView list = activity.findViewById(R.id.chatMessagesList);
                if (list.getAdapter().getItemCount() != 30) return false;
                activity.finish();
                return true;
            });
        }
        int pages = 0, opens = 0;
        for (Request request : requests) {
            HttpUrl url = request.url();
            if (PEOPLE.equals(url.encodedPath())) {
                assertEquals("GET", request.method());
                assertEquals(phone, url.queryParameter("keyword"));
                assertEquals(pages == 0 ? null : NEXT, url.queryParameter("cursor"));
                assertNull(url.queryParameter("q"));
                assertNull(url.queryParameter("after"));
                pages++;
            } else if (DIRECT.equals(url.encodedPath())) {
                assertEquals("POST", request.method());
                Buffer body = new Buffer();
                request.body().writeTo(body);
                assertEquals("3", new JSONObject(body.readUtf8()).getString("userId"));
                opens++;
            } else if ((ROOM + "/call-history").equals(url.encodedPath())) {
                assertEquals("GET", request.method());
                assertEquals("limit=30", url.encodedQuery());
            } else if ("/api/v1/friend-activity".equals(url.encodedPath())) {
                assertEquals("GET", request.method());
                assertEquals("received", url.queryParameter("view"));
                assertEquals("3", url.queryParameter("peer"));
                assertEquals("1", url.queryParameter("limit"));
            } else if (!ROOM.equals(url.encodedPath())) {
                assertEquals(HISTORY, url.encodedPath());
            }
        }
        assertEquals(2, pages);
        assertEquals(1, opens);
    }

    private static String summary(String type, String id, int unread) throws JSONException {
        JSONObject row = new JSONObject().put("conversationId", id).put("name", KEYWORD)
                .put("type", type).put("unreadCount", unread);
        boolean more = "DIRECT".equals(type);
        return new JSONObject().put("items", new JSONArray().put(row)).put("hasMore", more)
                .put("nextCursor", more ? NEXT : JSONObject.NULL).toString();
    }

    private static String person(String id, String name, String relationship, String next) throws JSONException {
        JSONObject row = new JSONObject().put("userId", id).put("displayName", name)
                .put("relationship", relationship);
        return new JSONObject().put("items", new JSONArray().put(row)).put("hasMore", next != null)
                .put("nextCursor", next == null ? JSONObject.NULL : next).toString();
    }

    private void search(boolean group) throws Exception {
        var context = new ContextWrapper(instrumentation.getTargetContext().getApplicationContext()) {
            Intent captured;

            @Override public void startActivity(Intent intent) {
                // ActivityScenario launches the room directly instead of opening the chat list.
                captured = intent;
            }
        };
        OkHttpClient offline = fixtures(group);
        instrumentation.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"),
                2, () -> "fixture", List.of(), offline));
        assertEquals(ChatListActivity.class.getName(), context.captured.getComponent().getClassName());
        Class<?> room = group ? GroupConversationActivity.class : ChatConversationActivity.class;
        Intent launch = group ? new Intent(context, room).putExtra("chat_id", "17")
                : ChatConversationActivity.intent(context, 17, 0);
        int listId = R.id.chatMessagesList;
        int inputId = R.id.chatMessageInput;
        int buttonId = R.id.chatSearchMessagesButton;
        try (ActivityScenario<ChatConversationActivity> scenario = ActivityScenario.launch(launch)) {
            await(room, "initial history", activity -> {
                RecyclerView list = activity.findViewById(listId);
                MessageAdapter rows = (MessageAdapter) list.getAdapter();
                View button = activity.findViewById(buttonId);
                if (rows.getItemCount() != 30 || !button.isShown() || !button.isEnabled()) return false;
                assertEquals(RecyclerView.NO_POSITION, rows.positionOf(TARGET));
                activity.<EditText>findViewById(inputId).setText(DRAFT);
                return button.performClick();
            });
            await(ChatSearchActivity.class, "search input", activity -> {
                EditText input = activity.findViewById(R.id.chatSearchInput);
                input.setText("obsolete");
                input.setText(KEYWORD);
                return true;
            });
            await(ChatSearchActivity.class, "first search page", activity -> {
                RecyclerView list = activity.findViewById(R.id.chatSearchList);
                if (list.getAdapter().getItemCount() != 1) return false;
                return activity.findViewById(R.id.chatSearchCount).performClick();
            });
            await(ChatSearchActivity.class, "second search page", activity -> {
                RecyclerView list = activity.findViewById(R.id.chatSearchList);
                RecyclerView.ViewHolder hit = list.findViewHolderForAdapterPosition(1);
                if (hit == null || list.hasPendingAdapterUpdates()) return false;
                ConversationAdapter adapter = (ConversationAdapter) list.getAdapter();
                assertEquals(TARGET, adapter.getCurrentList().get(1).anchor);
                return hit.itemView.performClick();
            });
            await(room, "selected history row", activity -> {
                RecyclerView list = activity.findViewById(listId);
                MessageAdapter rows = (MessageAdapter) list.getAdapter();
                LinearLayoutManager layout = (LinearLayoutManager) list.getLayoutManager();
                int position = rows.positionOf(TARGET);
                if (!list.isShown() || list.hasPendingAdapterUpdates() || position == RecyclerView.NO_POSITION
                        || position < layout.findFirstVisibleItemPosition()
                        || position > layout.findLastVisibleItemPosition()) return false;
                assertEquals(TARGET, rows.messageIdAt(position));
                assertEquals(60, rows.getItemCount());
                for (int i = 0; i < rows.getItemCount(); i++) assertEquals(i + 1, rows.messageIdAt(i));
                assertEquals(DRAFT, activity.<EditText>findViewById(inputId).getText().toString());
                return true;
            });
            scenario.onActivity(activity -> assertEquals(room, activity.getClass()));
        }
        int searches = 0, older = 0;
        for (Request request : requests) {
            HttpUrl url = request.url();
            assertEquals("GET", request.method());
            assertEquals("example.invalid", url.host());
            assertEquals("Bearer fixture", request.header("Authorization"));
            if (SEARCH.equals(url.encodedPath())) {
                searches++;
                assertEquals(KEYWORD, url.queryParameter("keyword"));
                assertEquals(searches == 1 ? null : NEXT, url.queryParameter("cursor"));
                assertNull(url.queryParameter("before"));
                assertNull(url.queryParameter("after"));
            } else if (HISTORY.equals(url.encodedPath())) {
                if (url.queryParameter("before") != null) {
                    assertEquals(BEFORE, url.queryParameter("before"));
                    assertNull(url.queryParameter("after"));
                    older++;
                } else if (url.queryParameter("after") != null) {
                    assertEquals("sync60", url.queryParameter("after"));
                }
            } else if ((ROOM + "/call-history").equals(url.encodedPath())) {
                assertEquals("30", url.queryParameter("limit"));
                assertNull(url.queryParameter("before"));
                assertNull(url.queryParameter("after"));
            } else if (!group && "/api/v1/friend-activity".equals(url.encodedPath())) {
                assertEquals("received", url.queryParameter("view"));
                assertEquals("3", url.queryParameter("peer"));
                assertEquals("1", url.queryParameter("limit"));
            } else {
                assertEquals(ROOM, url.encodedPath());
            }
        }
        assertEquals(2, searches);
        assertEquals(1, older);
    }

    private void await(Class<?> screen, String condition, Predicate<Activity> ready) throws Exception {
        Handler main = new Handler(Looper.getMainLooper());
        long deadline = SystemClock.uptimeMillis() + 10_000;
        while (SystemClock.uptimeMillis() < deadline) {
            FutureTask<Boolean> probe = new FutureTask<>(() -> {
                for (Activity activity : ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(Stage.RESUMED)) {
                    if (screen == activity.getClass() && !activity.isFinishing()) return ready.test(activity);
                }
                return false;
            });
            main.post(probe);
            if (probe.get(3, TimeUnit.SECONDS)) return;
            SystemClock.sleep(25);
        }
        fail("Timed out waiting for " + condition + " on " + screen.getSimpleName());
    }

    private OkHttpClient fixtures(boolean group) throws JSONException {
        JSONObject detail = new JSONObject().put("conversationId", "17").put("name", "Fixture")
                .put("type", group ? "GROUP" : "DIRECT").put("members", new JSONArray()
                        .put(new JSONObject().put("userId", "2").put("lastReadMessageId", "60"))
                        .put(new JSONObject().put("userId", "3")));
        String latest = page(60, 31).put("hasMore", true).put("nextCursor", BEFORE).toString();
        String older = page(30, 1).toString();
        String empty = page(0, 1).toString();
        String first = new JSONObject().put("hasMore", true).put("nextCursor", NEXT)
                .put("items", new JSONArray().put(message(53))).toString();
        String hits = new JSONObject().put("hasMore", false).put("nextCursor", JSONObject.NULL)
                .put("items", new JSONArray().put(message(TARGET)).put(message(3))).toString();
        String friend = person("1", "An", "FRIEND", NEXT);
        String stranger = person("3", "Lan", "NONE", null);
        return new OkHttpClient.Builder().addInterceptor(chain -> {
            Request request = chain.request();
            requests.add(request);
            HttpUrl url = request.url();
            String response = null;
            if (ROOM.equals(url.encodedPath()) || DIRECT.equals(url.encodedPath())) response = detail.toString();
            if ((ROOM + "/call-history").equals(url.encodedPath())
                    || "/api/v1/friend-activity".equals(url.encodedPath())) response = empty;
            if (PEOPLE.equals(url.encodedPath())) {
                if (url.queryParameter("cursor") == null) response = friend;
                else if (NEXT.equals(url.queryParameter("cursor"))) response = stranger;
            }
            if (SEARCH.equals(url.encodedPath())) {
                if (url.queryParameter("cursor") == null) response = first;
                else if (NEXT.equals(url.queryParameter("cursor"))) response = hits;
            }
            if (HISTORY.equals(url.encodedPath())) {
                if (BEFORE.equals(url.queryParameter("before"))) response = older;
                else if ("sync60".equals(url.queryParameter("after"))) response = empty;
                else if (url.querySize() == 1) response = latest;
            }
            // Never proceed to DNS or a real server, including on an unexpected request.
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(response == null ? 400 : 200).message("fixture")
                    .body(ResponseBody.create(response == null ? "{}" : response, null)).build();
        }).build();
    }

    private static JSONObject page(int newest, int oldest) throws JSONException {
        JSONArray items = new JSONArray();
        for (int id = newest; id >= oldest; id--) items.put(message(id));
        return new JSONObject().put("items", items).put("hasMore", false).put("nextCursor", JSONObject.NULL)
                .put("syncCursor", newest == 0 ? JSONObject.NULL : "sync" + newest);
    }

    private static JSONObject message(int id) throws JSONException {
        return new JSONObject().put("conversationId", "17").put("messageId", Integer.toString(id))
                .put("type", "TEXT").put("text", id == TARGET || id == 3 || id == 53 ? KEYWORD : "Row " + id)
                .put("sender", new JSONObject().put("userId", "3").put("displayName", "Lan"))
                .put("createdAt", "2026-12-17T18:15:45Z");
    }
}
