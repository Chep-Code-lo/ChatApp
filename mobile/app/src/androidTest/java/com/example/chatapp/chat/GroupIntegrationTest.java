package com.example.chatapp.chat;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.action.ViewActions.replaceText;
import static androidx.test.espresso.assertion.ViewAssertions.matches;
import static androidx.test.espresso.matcher.RootMatchers.isDialog;
import static androidx.test.espresso.matcher.ViewMatchers.withHint;
import static androidx.test.espresso.matcher.ViewMatchers.withId;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.View;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import com.example.chatapp.group.GroupDetailActivity;
import com.example.chatapp.group.GroupFriendRequestsActivity;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONObject;
import org.junit.Test;

public class GroupIntegrationTest {
    private volatile ChatRealtimeConnectionTest.Socket socket;
    private final AtomicInteger uploads = new AtomicInteger();
    private final AtomicInteger updates = new AtomicInteger();
    private volatile String name = "Original";

    @Test public void ownerRenamesThenAddsOneFriendAndSeesUpdatedMembers() {
        Instrumentation runner = InstrumentationRegistry.getInstrumentation();
        Context context = new ContextWrapper(runner.getTargetContext()) {
            @Override public void startActivity(Intent ignored) {}
        };
        AtomicInteger additions = new AtomicInteger();
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            String path = request.url().encodedPath();
            String body;
            int code = 200;
            if (path.equals("/api/v1/groups/17")) {
                if (request.method().equals("PATCH")) {
                    Buffer payload = new Buffer();
                    request.body().writeTo(payload);
                    assertEquals("{\"name\":\"New team\"}", payload.readUtf8());
                    updates.incrementAndGet();
                    name = "New team";
                } else assertEquals("GET", request.method());
                body = "{\"conversationId\":\"17\",\"status\":\"ACTIVE\",\"name\":\"" + name
                        + "\",\"members\":[{\"userId\":\"7\",\"displayName\":\"Owner\",\"role\":\"OWNER\"}"
                        + (additions.get() == 0 ? "" : ",{\"userId\":\"8\",\"displayName\":\"Lan\",\"role\":\"MEMBER\"}")
                        + "]}";
            } else if (path.equals("/api/v1/friends") && request.method().equals("GET")) {
                body = "{\"items\":[{\"userId\":\"8\",\"displayName\":\"Lan\",\"relationship\":\"FRIEND\"}],\"hasMore\":false}";
            } else if (path.equals("/api/v1/groups/17/members") && request.method().equals("POST")) {
                Buffer payload = new Buffer();
                request.body().writeTo(payload);
                assertEquals("{\"userIds\":[8]}", payload.readUtf8());
                additions.incrementAndGet();
                code = 204;
                body = "";
            } else throw new IOException("Unexpected fixture route " + path);
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(code).message("fixture").body(json(body)).build();
        }).build();
        runner.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"), 7,
                () -> "fixture", List.of(), offline, ChatRealtimeConnectionTest.Socket::new));
        try (ActivityScenario<GroupDetailActivity> screen =
                     ActivityScenario.launch(GroupDetailActivity.intent(context, 17))) {
            await(() -> visible(screen, "Original"));
            onView(withId(R.id.groupRenameButton)).perform(click());
            onView(withHint(R.string.group_ui_name_hint)).perform(replaceText("New team"));
            onView(withText(R.string.group_edit_save)).perform(click());
            await(() -> updates.get() == 1 && visible(screen, "New team"));
            onView(withId(R.id.groupDetailAddMemberButton)).perform(click());
            await(() -> {
                boolean[] ready = {false};
                runner.runOnMainSync(() -> {
                    for (View root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                        View check = root.findViewById(R.id.groupPersonCheck);
                        if (check != null && check.isShown() && check.isEnabled()) ready[0] = true;
                    }
                });
                return ready[0];
            });
            onView(withId(R.id.groupPersonCheck)).perform(click());
            onView(withId(R.id.groupSendFriendRequestButton)).perform(click());
            await(() -> {
                if (additions.get() != 1) return false;
                boolean[] shown = {false};
                screen.onActivity(a -> {
                    android.widget.TextView person = a.findViewById(R.id.groupPersonName);
                    shown[0] = person != null && person.isShown() && "Lan".contentEquals(person.getText());
                });
                return shown[0];
            });
            assertEquals(1, updates.get());
            assertEquals(1, additions.get());
        } finally {
            runner.runOnMainSync(ChatActivity::clearSession);
        }
    }

    @Test public void ownerReceivesLiveRenameThenPicksUploadsAndAppliesOnePhoto() throws Exception {
        Instrumentation runner = InstrumentationRegistry.getInstrumentation();
        Context context = new ContextWrapper(runner.getTargetContext()) {
            @Override public void startActivity(Intent intent) {}
        };
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Bitmap bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888);
        bitmap.compress(Bitmap.CompressFormat.JPEG, 90, bytes);
        bitmap.recycle();
        byte[] jpeg = bytes.toByteArray();
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, "group-test.jpg");
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        Uri uri = context.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        assertNotNull(uri);
        Instrumentation.ActivityMonitor picker = new Instrumentation.ActivityMonitor() {
            @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
                if (!MediaStore.ACTION_PICK_IMAGES.equals(intent.getAction())) return null;
                assertEquals("image/*", intent.getType());
                return new Instrumentation.ActivityResult(Activity.RESULT_OK, new Intent().setData(uri));
            }
        };
        runner.addMonitor(picker);
        try {
            try (OutputStream out = context.getContentResolver().openOutputStream(uri)) { out.write(jpeg); }
            OkHttpClient offline = new OkHttpClient.Builder().followRedirects(false).addInterceptor(chain -> {
                var req = chain.request();
                String path = req.url().encodedPath();
                int code = 200;
                ResponseBody body;
                if (path.equals("/api/v1/files") && req.method().equals("POST")) {
                    Buffer multipart = new Buffer();
                    req.body().writeTo(multipart);
                    assertTrue(multipart.readUtf8().contains("IMAGE"));
                    uploads.incrementAndGet();
                    code = 201;
                    body = json("{\"kind\":\"IMAGE\",\"fileId\":\"81\",\"sizeBytes\":" + jpeg.length + "}");
                } else if (path.equals("/api/v1/files/81/thumbnail")) {
                    body = ResponseBody.create(jpeg, MediaType.get("image/jpeg"));
                } else {
                    if (path.equals("/api/v1/groups/17/avatar") && req.method().equals("PUT")) {
                        Buffer payload = new Buffer();
                        req.body().writeTo(payload);
                        assertEquals("{\"fileId\":\"81\"}", payload.readUtf8());
                        updates.incrementAndGet();
                    } else if (!path.equals("/api/v1/groups/17") || !req.method().equals("GET")) {
                        throw new IOException("Unexpected fixture route " + path);
                    }
                    body = json("{\"conversationId\":17,\"status\":\"ACTIVE\",\"name\":\"" + name
                            + "\",\"members\":[{\"userId\":7,\"displayName\":\"Owner\",\"role\":\"OWNER\"}],\"avatarFileId\":"
                            + (updates.get() > 0 ? "81" : "null") + "}");
                }
                return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1)
                        .code(code).message("fixture").body(body).build();
            }).build();
            String token = ChatRealtimeConnectionTest.jwt(7, UUID.randomUUID(), "access",
                    Instant.now().getEpochSecond() + 600);
            runner.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"), 7,
                    () -> token, List.of(), offline, (req, listener) ->
                            socket = new ChatRealtimeConnectionTest.Socket(req, listener)));
            try (ActivityScenario<GroupDetailActivity> screen = ActivityScenario.launch(
                    new Intent(context, GroupDetailActivity.class).putExtra("chat_id", "17"))) {
                await(() -> socket != null);
                socket.listener.onOpen(socket, socket.response(101));
                await(() -> visible(screen, "Original"));
                name = "Renamed";
                socket.event("rename", "group.updated", new JSONObject().put("conversationId", 17));
                await(() -> visible(screen, "Renamed"));
                onView(withId(R.id.groupChangePhotoButton)).perform(click());
                onView(withId(R.id.toolbarTitle)).inRoot(isDialog())
                        .check(matches(withText(R.string.group_change_avatar)));
                onView(withId(R.id.mediaGalleryButton)).perform(click());
                await(() -> {
                    boolean[] ready = {false};
                    screen.onActivity(a -> {
                        var fragment = a.getSupportFragmentManager().findFragmentByTag("media.picker");
                        ready[0] = fragment != null && fragment.requireView().findViewById(R.id.mediaUploadConfirm).isShown();
                    });
                    return ready[0];
                });
                onView(withId(R.id.mediaUploadConfirm)).perform(click());
                await(() -> {
                    boolean[] shown = {false};
                    screen.onActivity(a -> {
                        View photo = a.findViewById(R.id.groupDetailAvatar);
                        shown[0] = updates.get() == 1 && photo.isShown() && photo.getPaddingLeft() == 0;
                    });
                    return shown[0];
                });
                assertEquals(1, uploads.get());
            }
        } finally {
            runner.removeMonitor(picker);
            runner.runOnMainSync(ChatActivity::clearSession);
            context.getContentResolver().delete(uri, null, null);
        }
    }

    @Test public void incomingFriendRequestAppearsWhileInboxStaysOpen() throws Exception {
        Instrumentation runner = InstrumentationRegistry.getInstrumentation();
        Context context = new ContextWrapper(runner.getTargetContext()) {
            @Override public void startActivity(Intent intent) {}
        };
        var pending = new java.util.concurrent.atomic.AtomicBoolean();
        String row = new JSONObject().put("requestId", 12).put("senderId", 8).put("receiverId", 7)
                .put("status", "PENDING").put("occurredAt", "2025-01-01T00:00:00Z")
                .put("otherUser", new JSONObject().put("userId", "8").put("displayName", "Lan")).toString();
        var received = new java.util.concurrent.CopyOnWriteArrayList<okhttp3.Request>();
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            var req = chain.request();
            received.add(req);
            if (req.url().encodedPath().equals("/api/v1/call-rooms/active")
                    || req.url().encodedPath().equals("/api/v1/calls/active")) {
                return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                        .body(json("{}")).build();
            }
            return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                    .body(json("{\"items\":[" + (pending.get() ? row : "") + "]}")).build();
        }).build();
        String token = ChatRealtimeConnectionTest.jwt(7, UUID.randomUUID(), "access",
                Instant.now().getEpochSecond() + 600);
        runner.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"), 7,
                () -> token, List.of(), offline, (req, listener) ->
                        socket = new ChatRealtimeConnectionTest.Socket(req, listener)));
        try (ActivityScenario<GroupFriendRequestsActivity> screen = ActivityScenario.launch(
                new Intent(context, GroupFriendRequestsActivity.class))) {
            await(() -> socket != null);
            socket.listener.onOpen(socket, socket.response(101));
            await(() -> {
                boolean[] empty = {false};
                screen.onActivity(a -> empty[0] = a.getString(R.string.group_requests_no_received)
                        .contentEquals(a.<android.widget.TextView>findViewById(R.id.groupRequestsStatus).getText()));
                return empty[0];
            });
            pending.set(true);
            socket.event("request-created", "friend.request.created", new JSONObject().put("requestId", 12));
            await(() -> {
                boolean[] visible = {false};
                screen.onActivity(a -> {
                    androidx.recyclerview.widget.RecyclerView list = a.findViewById(R.id.groupRequestsList);
                    var holder = list.findViewHolderForAdapterPosition(0);
                    if (holder == null || list.getAdapter().getItemCount() != 1) return;
                    visible[0] = "Lan".contentEquals(holder.itemView.<android.widget.TextView>
                            findViewById(R.id.groupPersonName).getText())
                            && holder.itemView.findViewById(R.id.requestAccept).isShown()
                            && holder.itemView.findViewById(R.id.requestDecline).isShown();
                });
                return visible[0];
            });
            // Assert on the test thread so a bad fixture route cannot crash the instrumentation process.
            int refreshes = 0;
            for (var req : received) {
                assertEquals("GET", req.method());
                if (req.url().encodedPath().equals("/api/v1/call-rooms/active")
                        || req.url().encodedPath().equals("/api/v1/calls/active")) continue;
                assertEquals("/api/v1/friend-activity", req.url().encodedPath());
                assertEquals("received", req.url().queryParameter("view"));
                assertNull(req.url().queryParameter("peer"));
                refreshes++;
            }
            assertTrue(refreshes >= 2);
        } finally {
            runner.runOnMainSync(ChatActivity::clearSession);
        }
    }

    private static ResponseBody json(String text) {
        return ResponseBody.create(text, MediaType.get("application/json"));
    }

    private static boolean visible(ActivityScenario<GroupDetailActivity> screen, String expected) {
        boolean[] visible = {false};
        screen.onActivity(a -> {
            android.widget.TextView title = a.findViewById(R.id.groupDetailName);
            visible[0] = title.isShown() && expected.contentEquals(title.getText());
        });
        return visible[0];
    }

    private static void await(BooleanSupplier condition) {
        long deadline = SystemClock.elapsedRealtime() + 8000;
        while (!condition.getAsBoolean()) {
            if (SystemClock.elapsedRealtime() >= deadline) fail("Timed out waiting for group UI");
            SystemClock.sleep(40);
        }
    }
}
