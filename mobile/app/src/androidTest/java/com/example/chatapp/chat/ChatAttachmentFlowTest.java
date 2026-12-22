package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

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
import android.view.inspector.WindowInspector;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.lifecycle.Lifecycle;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import com.example.chatapp.group.GroupConversationActivity;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import okhttp3.MediaType;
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
public class ChatAttachmentFlowTest {
    private static final String ROOM = "/api/v1/conversations/17";
    private static final String FILE_ID = "9007199254740993";
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final Context context = new ContextWrapper(runner.getTargetContext().getApplicationContext()) {
        @Override public void startActivity(Intent intent) {} // Launch the room directly.
    };
    private final OkHttpClient offline = new OkHttpClient.Builder().followRedirects(false)
            .dns(host -> { throw new AssertionError("Unexpected network call"); })
            .addInterceptor(chain -> respond(chain.request())).build();
    private final CountDownLatch returned = new CountDownLatch(1);
    private final CountDownLatch uploading = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final AtomicInteger groupChecks = new AtomicInteger();
    private final AtomicInteger uploads = new AtomicInteger();
    private final List<String> payloads = new CopyOnWriteArrayList<>();
    private volatile JSONObject saved;
    private byte[] thumbnail;
    private final AtomicInteger thumbnailReads = new AtomicInteger();
    private boolean deferred;
    private volatile String groupDetail;
    private final AtomicInteger documents = new AtomicInteger();
    private final AtomicInteger photos = new AtomicInteger();
    private Uri document;
    private final Instrumentation.ActivityMonitor picker = new Instrumentation.ActivityMonitor() {
        @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
            if (Intent.ACTION_OPEN_DOCUMENT.equals(intent.getAction())) documents.incrementAndGet();
            else if (MediaStore.ACTION_PICK_IMAGES.equals(intent.getAction())) photos.incrementAndGet();
            else return null;
            return document == null ? new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                    : new Instrumentation.ActivityResult(Activity.RESULT_OK, new Intent().setData(document));
        }
    };

    @After public void cleanup() {
        release.countDown();
        runner.removeMonitor(picker);
        runner.runOnMainSync(ChatActivity::clearSession);
        if (document != null) runner.getTargetContext().getContentResolver().delete(document, null, null);
    }

    private void login(long user) {
        runner.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"),
                user, () -> "fixture", List.of(), offline));
    }

    private ActivityScenario<ChatConversationActivity> room() {
        Intent launch = groupDetail == null ? ChatConversationActivity.intent(context, 17, 0)
                : new Intent(context, GroupConversationActivity.class).putExtra("chat_id", "17");
        return ActivityScenario.launch(launch);
    }

    private boolean compact() {
        return context.getResources().getConfiguration().screenWidthDp < 420;
    }

    private void chooseAttachment(int label) {
        if (compact()) androidx.test.espresso.Espresso.onView(
                androidx.test.espresso.matcher.ViewMatchers.withText(label))
                .inRoot(androidx.test.espresso.matcher.RootMatchers.isPlatformPopup())
                .perform(androidx.test.espresso.action.ViewActions.click());
    }

    private void beginUpload(ActivityScenario<ChatConversationActivity> screen) throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, "chat-" + System.nanoTime() + ".txt");
        values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        document = context.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        assertNotNull(document);
        try (OutputStream out = context.getContentResolver().openOutputStream(document)) {
            out.write("hello".getBytes(StandardCharsets.UTF_8));
        }
        runner.addMonitor(picker);
        await(screen, "attachment button", host -> {
            View attach = host.findViewById(R.id.chatAttachButton);
            if (!attach.isShown() || !attach.isEnabled()) return false;
            assertTrue(attach.performClick());
            if (!compact()) attach.performClick();
            return true;
        });
        chooseAttachment(R.string.chat_file);
        await(screen, "document preview", host -> {
            View confirm = host.findViewById(R.id.mediaUploadConfirm);
            if (confirm == null) return false;
            if (!confirm.isShown() || !confirm.isEnabled()) return false;
            assertNull(host.findViewById(R.id.mediaPickerOptions));
            assertFalse(host.findViewById(R.id.chatComposerBar).isShown());
            assertTrue(confirm.performClick());
            confirm.performClick();
            return true;
        });
        assertTrue(uploading.await(15, TimeUnit.SECONDS));
    }

    @Test public void pendingThumbnailRetriesAfterNotFound() throws Exception {
        deferred = true;
        videoWithCaption();
        assertTrue(thumbnailReads.get() >= 2);
    }

    @Test public void incomingVideoShowsAuthenticatedThumbnailAndCaption() throws Exception {
        videoWithCaption();
    }

    private void videoWithCaption() throws Exception {
        login(2);
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        Bitmap preview = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888);
        assertTrue(preview.compress(Bitmap.CompressFormat.JPEG, 80, bytes));
        thumbnail = bytes.toByteArray();
        JSONObject video = new JSONObject().put("fileId", FILE_ID).put("kind", "VIDEO")
                .put("originalName", "clip.mp4").put("mimeType", "video/mp4")
                .put("sizeBytes", 4096).put("thumbnailAvailable", !deferred);
        saved = new JSONObject().put("conversationId", "17").put("messageId", "61")
                .put("sender", new JSONObject().put("userId", "3").put("displayName", "Peer"))
                .put("type", "VIDEO").put("text", "Caption").put("attachments", new JSONArray().put(video))
                .put("createdAt", "2026-12-17T18:15:45Z");
        try (ActivityScenario<ChatConversationActivity> screen = room()) {
            await(screen, "video thumbnail", host -> {
                View row = firstRow(host.findViewById(R.id.chatMessagesList));
                if (row == null) return false;
                ImageView image = row.findViewById(R.id.chatMessageImage);
                if (!image.isShown() || image.getDrawable() == null) return false;
                assertEquals("clip.mp4", row.<TextView>findViewById(R.id.chatMessageAttachmentName).getText().toString());
                assertEquals("Caption", row.<TextView>findViewById(R.id.chatMessageText).getText().toString());
                return true;
            });
        }
        assertEquals(0, uploads.get());
        assertTrue(payloads.isEmpty());
    }

    @Test public void secondFileOpensItsOwnPreviewInServerOrder() throws Exception {
        openFile(true);
    }

    @Test public void receivedFileOpensAuthenticatedRangePreviewFromBubble() throws Exception {
        openFile(false);
    }

    private void openFile(boolean multiple) throws Exception {
        login(2);
        JSONObject file = new JSONObject().put("fileId", FILE_ID).put("kind", "FILE")
                .put("originalName", "note.txt").put("mimeType", "text/plain").put("sizeBytes", 5);
        JSONArray attachments = new JSONArray();
        if (multiple) attachments.put(new JSONObject(file.toString())
                .put("fileId", "9007199254740994").put("originalName", "first.txt"));
        saved = new JSONObject().put("conversationId", "17").put("messageId", "61")
                .put("sender", new JSONObject().put("userId", "3")).put("type", "FILE")
                .put("attachments", attachments.put(file)).put("createdAt", "2026-12-17T18:15:45Z");
        try (ActivityScenario<ChatConversationActivity> screen = room()) {
            await(screen, "open file", host -> {
                View row = firstRow(host.findViewById(R.id.chatMessagesList));
                if (row == null) return false;
                android.view.ViewGroup files = row.findViewById(R.id.chatMessageAttachments);
                assertEquals(multiple ? 2 : 1, files.getChildCount());
                View selected = files.getChildAt(files.getChildCount() - 1);
                assertEquals("note.txt", selected.<TextView>findViewById(R.id.chatMessageAttachmentName)
                        .getText().toString());
                return selected.findViewById(R.id.chatMessageAttachment).performClick();
            });
            await(screen, "verified download", host -> {
                for (View window : WindowInspector.getGlobalWindowViews()) {
                    TextView text = window.findViewById(R.id.mediaPreviewHint);
                    if (text != null && "hello".contentEquals(text.getText())) return true;
                }
                return false;
            });
        }
        assertTrue(payloads.isEmpty());
        assertEquals(0, uploads.get());
    }

    @Test public void sameAccountNewLoginCannotReceivePreviousUpload() throws Exception {
        switchDuringUpload(2);
    }

    @Test public void differentAccountCannotReceivePreviousUpload() throws Exception {
        switchDuringUpload(3);
    }

    private void switchDuringUpload(long nextUser) throws Exception {
        login(2);
        try (ActivityScenario<ChatConversationActivity> old = room()) {
            beginUpload(old);
            login(nextUser);
            release.countDown();
            assertTrue(returned.await(10, TimeUnit.SECONDS));
        }
        try (ActivityScenario<ChatConversationActivity> next = room()) {
            await(next, "new session", host -> host.findViewById(R.id.chatAttachButton).isEnabled());
            next.onActivity(host -> {
                assertEquals(nextUser, host.session.user);
                assertTrue(host.session.outbox.snapshot(17).isEmpty());
                assertNull(host.getSupportFragmentManager().findFragmentByTag("media.picker"));
            });
        }
        assertEquals(1, uploads.get());
        assertTrue(payloads.isEmpty());
    }

    @Test public void groupPhotoPreviewSurvivesRotationAndDiscardKeepsText() throws Exception {
        groupDetail = group("ACTIVE", true);
        checkPhotoPreview();
        assertEquals(1, groupChecks.get());
    }

    @Test public void directPhotoPreviewSurvivesRotationAndDiscardKeepsText() throws Exception {
        checkPhotoPreview();
        assertEquals(0, groupChecks.get());
    }

    private void checkPhotoPreview() throws Exception {
        login(2);
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, "composer-" + System.nanoTime() + ".jpg");
        values.put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg");
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        document = context.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        assertNotNull(document);
        Bitmap image = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888);
        image.eraseColor(0xff7a91c2);
        try (OutputStream out = context.getContentResolver().openOutputStream(document)) {
            assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 90, out));
        } finally {
            image.recycle();
        }
        runner.addMonitor(picker);
        try (ActivityScenario<ChatConversationActivity> screen = room()) {
            await(screen, "photo shortcut", host -> {
                View photo = host.findViewById(compact() ? R.id.chatAttachButton : R.id.chatPhotoButton);
                if (!photo.isShown() || !photo.isEnabled()) return false;
                host.<TextView>findViewById(R.id.chatMessageInput).setText("Draft");
                assertTrue(host.findViewById(R.id.chatRecordButton).isShown());
                assertTrue(host.findViewById(R.id.chatAttachButton).isShown());
                return photo.performClick();
            });
            chooseAttachment(R.string.chat_image);
            await(screen, "inline thumbnail", host -> {
                ImageView thumbnail = host.findViewById(R.id.mediaUploadImage);
                return thumbnail != null && thumbnail.isShown() && thumbnail.getDrawable() != null
                        && host.findViewById(R.id.mediaUploadConfirm).isShown();
            });
            screen.recreate();
            await(screen, "restored preview", host -> {
                View preview = host.findViewById(R.id.mediaUploadImage);
                if (preview == null || !preview.isShown()) return false;
                assertNull(host.findViewById(R.id.mediaPickerOptions));
                assertFalse(host.findViewById(R.id.chatComposerBar).isShown());
                return host.findViewById(R.id.mediaUploadDiscard).performClick();
            });
            await(screen, "restored text draft", host -> host.findViewById(R.id.chatComposerBar).isShown()
                    && "Draft".contentEquals(host.<TextView>findViewById(R.id.chatMessageInput).getText()));
        }
        assertEquals(1, photos.get());
        assertEquals(0, documents.get());
        assertEquals(0, uploads.get());
        assertTrue(payloads.isEmpty());
    }

    @Test public void groupMicChecksMembershipOnceWithoutOpeningTheAttachmentMenu() throws Exception {
        runner.getUiAutomation().grantRuntimePermission(context.getPackageName(), android.Manifest.permission.RECORD_AUDIO);
        login(2);
        groupDetail = group("ACTIVE", true);
        try (ActivityScenario<ChatConversationActivity> screen = room()) {
            await(screen, "group mic", host -> {
                View record = host.findViewById(R.id.chatRecordButton);
                return record.isShown() && record.isEnabled() && record.performClick();
            });
            screen.onActivity(host -> assertNull(host.getSupportFragmentManager().findFragmentByTag("media.picker")));
            await(screen, "recording", host -> {
                for (View window : WindowInspector.getGlobalWindowViews()) {
                    TextView stop = window.findViewById(android.R.id.button1);
                    if (stop != null && host.getString(R.string.chat_voice_stop).contentEquals(stop.getText())) {
                        window.findViewById(android.R.id.button2).performClick();
                        return true;
                    }
                }
                return false;
            });
        }
        assertEquals(1, groupChecks.get());
        assertEquals(0, uploads.get());
    }

    @Test public void activeGroupMemberCanOpenPicker() throws Exception {
        checkGroup("ACTIVE", true);
    }

    @Test public void activeGroupSendsFileOnceAndShowsConflictWithoutReupload() throws Exception {
        login(2);
        groupDetail = group("ACTIVE", true);
        try (ActivityScenario<ChatConversationActivity> screen = room()) {
            beginUpload(screen);
            release.countDown();
            await(screen, "group conflict", host -> {
                View row = firstRow(host.findViewById(R.id.chatMessagesList));
                if (row == null) return false;
                TextView status = row.findViewById(R.id.chatMessageStatus);
                return host.getString(R.string.chat_failed_details).contentEquals(status.getText())
                        && row.findViewById(R.id.chatMessageBubble).performClick();
            });
            await(screen, "conflict dialog", host -> {
                for (View window : WindowInspector.getGlobalWindowViews()) {
                    TextView message = window.findViewById(android.R.id.message);
                    if (message == null || !message.isShown()) continue;
                    assertEquals(host.getString(R.string.chat_attachment_conflict), message.getText().toString());
                    return window.findViewById(android.R.id.button2).performClick();
                }
                return false;
            });
        }
        assertEquals(1, groupChecks.get());
        assertEquals(1, uploads.get());
        assertEquals(1, payloads.size());
        assertEquals(FILE_ID, new JSONObject(payloads.get(0)).getJSONArray("attachmentIds").get(0));
    }

    @Test public void closedGroupDisablesPicker() throws Exception {
        checkGroup("CLOSED", true);
    }

    @Test public void removedMemberCannotOpenPicker() throws Exception {
        checkGroup("ACTIVE", false);
    }

    private static String group(String status, boolean member) throws JSONException {
        return new JSONObject().put("conversationId", "17").put("status", status)
                .put("members", new JSONArray().put(new JSONObject().put("userId", member ? "2" : "3"))).toString();
    }

    private void checkGroup(String status, boolean member) throws Exception {
        login(2);
        groupDetail = group(status, member);
        runner.addMonitor(picker);
        try (ActivityScenario<ChatConversationActivity> screen = room()) {
            await(screen, "group attachment button", host -> {
                View button = host.findViewById(R.id.chatAttachButton);
                return button.isShown() && button.isEnabled() && button.performClick();
            });
            chooseAttachment(R.string.chat_file);
            if (!member) {
                long deadline = SystemClock.uptimeMillis() + 15_000;
                while (screen.getState() != Lifecycle.State.DESTROYED && SystemClock.uptimeMillis() < deadline) {
                    SystemClock.sleep(40);
                }
                assertEquals(Lifecycle.State.DESTROYED, screen.getState());
            } else if ("CLOSED".equals(status)) {
                await(screen, "closed group", host -> !host.findViewById(R.id.chatAttachButton).isEnabled()
                        && !host.findViewById(R.id.chatRecordButton).isEnabled()
                        && !host.findViewById(R.id.chatPhotoButton).isEnabled()
                        && host.getString(R.string.group_members_closed).contentEquals(
                                host.<TextView>findViewById(R.id.toolbarSubtitle).getText()));
                screen.onActivity(host -> assertNull(host.getSupportFragmentManager().findFragmentByTag("media.picker")));
            } else {
                await(screen, "cancelled document picker", host -> documents.get() == 1
                        && host.getSupportFragmentManager().findFragmentByTag("media.picker") == null
                        && host.findViewById(R.id.chatComposerBar).isShown());
            }
        }
        assertEquals(1, groupChecks.get());
        assertEquals(0, uploads.get());
        assertTrue(payloads.isEmpty());
    }

    @Test public void rotateDuringUploadThenRetryFailedMessageWithoutUploadingAgain() throws Exception {
        login(2);
        try (ActivityScenario<ChatConversationActivity> screen = room()) {
            beginUpload(screen);
            screen.recreate();
            await(screen, "restored upload", host -> dialog(host).findViewById(R.id.mediaUploadDiscard).isShown());
            assertTrue(payloads.isEmpty());
            release.countDown();
            await(screen, "failed message", host -> failedBubble(host) != null);
            screen.recreate();
            await(screen, "restored retry", host -> {
                View retry = failedBubble(host);
                if (retry == null || !host.findViewById(R.id.chatSendButton).isEnabled()) return false;
                assertEquals(1, payloads.size());
                assertTrue(retry.performClick());
                retry.performClick();
                return true;
            });
            await(screen, "server attachment", host -> {
                RecyclerView list = host.findViewById(R.id.chatMessagesList);
                View row = firstRow(list);
                if (row == null || ((MessageAdapter) list.getAdapter()).messageIdAt(0) != 61) return false;
                TextView name = row.findViewById(R.id.chatMessageAttachmentName);
                assertTrue(name.isShown());
                assertEquals("server-confirmed.txt", name.getText().toString());
                assertEquals(1, list.getAdapter().getItemCount());
                return true;
            });
        }
        assertEquals(1, uploads.get());
        assertEquals(2, payloads.size());
        assertEquals(payloads.get(0), payloads.get(1));
        JSONObject body = new JSONObject(payloads.get(0));
        assertEquals(3, body.length());
        assertEquals("FILE", body.getString("type"));
        String uuid = body.getString("clientMessageId");
        assertEquals(uuid, UUID.fromString(uuid).toString());
        assertEquals(1, body.getJSONArray("attachmentIds").length());
        assertEquals(FILE_ID, body.getJSONArray("attachmentIds").get(0));
    }

    private static View dialog(ChatConversationActivity host) {
        return host.getSupportFragmentManager().findFragmentByTag("media.picker").requireView();
    }

    private static View firstRow(RecyclerView list) {
        if (!list.isShown() || list.hasPendingAdapterUpdates()) return null;
        RecyclerView.ViewHolder holder = list.findViewHolderForAdapterPosition(0);
        return holder == null ? null : holder.itemView;
    }

    private static View failedBubble(ChatConversationActivity host) {
        View row = firstRow(host.findViewById(R.id.chatMessagesList));
        if (row == null) return null;
        TextView status = row.findViewById(R.id.chatMessageStatus);
        return host.getString(R.string.chat_failed_retry).contentEquals(status.getText())
                ? row.findViewById(R.id.chatMessageBubble) : null;
    }

    private static void await(ActivityScenario<ChatConversationActivity> screen, String step,
                              Predicate<ChatConversationActivity> ready) {
        long deadline = SystemClock.uptimeMillis() + 30_000;
        AtomicBoolean done = new AtomicBoolean();
        while (SystemClock.uptimeMillis() < deadline) {
            screen.onActivity(host -> done.set(ready.test(host)));
            if (done.get()) return;
            SystemClock.sleep(40);
        }
        fail("Timed out waiting for " + step);
    }

    private Response respond(Request request) throws IOException {
        String path = request.url().encodedPath();
        if (!"example.invalid".equals(request.url().host()) || !"Bearer fixture".equals(request.header("Authorization"))) {
            throw new IOException("Unexpected origin or session");
        }
        try {
            if ("GET".equals(request.method()) && ("/api/v1/files/" + FILE_ID + "/content").equals(path)) {
                assertEquals("bytes=0-", request.header("Range"));
                return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
                        .header("Content-Range", "bytes 0-4/5").code(206)
                        .body(ResponseBody.create("hello", MediaType.get("text/plain"))).build();
            }
            if (thumbnail != null && "GET".equals(request.method())
                    && ("/api/v1/files/" + FILE_ID + "/thumbnail").equals(path)) {
                if (thumbnailReads.incrementAndGet() == 1 && deferred) return reply(request, 404, "{}");
                return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
                        .code(200).body(ResponseBody.create(thumbnail, MediaType.get("image/jpeg"))).build();
            }
            if ("GET".equals(request.method()) && "/api/v1/groups/17".equals(path) && groupDetail != null) {
                groupChecks.incrementAndGet();
                return reply(request, 200, groupDetail);
            }
            if ("GET".equals(request.method()) && ROOM.equals(path)) {
                String type = groupDetail == null ? "DIRECT" : "GROUP";
                return reply(request, 200, "{\"conversationId\":\"17\",\"type\":\"" + type + "\",\"name\":\"Fixture\","
                        + "\"members\":[{\"userId\":\"2\"},{\"userId\":\"3\"}]}");
            }
            if ("GET".equals(request.method()) && (ROOM + "/messages").equals(path)) {
                JSONObject latest = saved;
                JSONArray items = new JSONArray();
                if (latest != null && request.url().queryParameter("after") == null) items.put(latest);
                return reply(request, 200, new JSONObject().put("items", items).put("hasMore", false)
                        .put("nextCursor", JSONObject.NULL).put("syncCursor", items.length() == 0 ? JSONObject.NULL : "sync61")
                        .toString());
            }
            if ("PUT".equals(request.method()) && (ROOM + "/read").equals(path)) return reply(request, 204, "");
            JSONObject file = new JSONObject().put("fileId", FILE_ID).put("kind", "FILE").put("sizeBytes", 5)
                    .put("mimeType", "text/plain").put("thumbnailAvailable", false);
            if ("POST".equals(request.method()) && "/api/v1/files".equals(path)) {
                uploads.incrementAndGet();
                request.body().writeTo(new Buffer());
                uploading.countDown();
                if (!release.await(45, TimeUnit.SECONDS)) throw new IOException("Upload not released");
                returned.countDown();
                return reply(request, 201, file.put("originalName", "uploaded.txt").toString());
            }
            if ("POST".equals(request.method()) && (ROOM + "/messages").equals(path)) {
                Buffer buffer = new Buffer();
                request.body().writeTo(buffer);
                String payload = buffer.readUtf8();
                payloads.add(payload);
                if (groupDetail != null) return reply(request, 409, "{\"code\":\"CONFLICT\"}");
                if (payloads.size() == 1) return reply(request, 503, "{}");
                saved = new JSONObject().put("conversationId", "17").put("messageId", "61").put("type", "FILE")
                        .put("clientMessageId", new JSONObject(payload).getString("clientMessageId"))
                        .put("sender", new JSONObject().put("userId", "2").put("displayName", "Me"))
                        .put("attachments", new JSONArray().put(file.put("originalName", "server-confirmed.txt")))
                        .put("createdAt", "2026-12-17T18:15:45Z");
                return reply(request, 200, saved.toString());
            }
        } catch (JSONException | InterruptedException error) {
            throw new IOException(error);
        }
        throw new IOException("Unexpected route " + path);
    }

    private static Response reply(Request request, int status, String body) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(status).message("fixture").body(ResponseBody.create(body, null)).build();
    }
}
