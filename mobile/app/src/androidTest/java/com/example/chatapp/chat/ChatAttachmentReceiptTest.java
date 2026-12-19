package com.example.chatapp.chat;

import static org.junit.Assert.*;

import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import java.net.URI;
import java.util.List;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class ChatAttachmentReceiptTest {
    private static final String ID = "9007199254740993";
    private final ChatOutbox outbox = new ChatOutbox();

    private ChatOutbox.Draft queue(String type) {
        return outbox.queueAttachment(17, new ChatAttachment(ID, type, "local",
                "IMAGE".equals(type) ? "image/jpeg" : "video/mp4", 4800, false));
    }

    private static JSONObject receipt(ChatOutbox.Draft draft) throws Exception {
        ChatAttachment file = draft.attachment;
        JSONObject item = new JSONObject().put("fileId", file.fileId).put("kind", file.type)
                .put("mimeType", file.mimeType).put("sizeBytes", file.sizeBytes)
                .put("originalName", "server").put("thumbnailAvailable", true);
        return new JSONObject().put("messageId", "61").put("conversationId", "17")
                .put("sender", new JSONObject().put("userId", "2"))
                .put("clientMessageId", draft.id).put("type", file.type).put("text", JSONObject.NULL)
                .put("attachments", new JSONArray().put(item)).put("createdAt", "2026-12-18T09:00:00Z");
    }

    @Test public void imageEventBeforeCreatedResponseConfirmsOnce() throws Exception {
        eventFirst("IMAGE", 201);
    }

    @Test public void videoEventBeforeReplayedResponseConfirmsOnce() throws Exception {
        eventFirst("VIDEO", 200);
    }

    private void eventFirst(String type, int status) throws Exception {
        ChatOutbox.Draft draft = queue(type);
        JSONObject event = receipt(draft);
        String expected = new JSONObject().put("clientMessageId", draft.id).put("type", type)
                .put("attachmentIds", new JSONArray().put(ID)).toString();
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            assertEquals("POST", chain.request().method());
            assertEquals("/api/v1/conversations/17/messages", chain.request().url().encodedPath());
            assertEquals("Bearer current", chain.request().header("Authorization"));
            Buffer sent = new Buffer();
            chain.request().body().writeTo(sent);
            assertEquals(expected, sent.readUtf8());
            assertTrue(ChatTextReceipt.accept(outbox, event, 17, 2));
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(status).message("fixture").body(ResponseBody.create(event.toString(), null)).build();
        }).build();
        ChatData api = new ChatData(URI.create("https://example.invalid"), () -> "current", client);
        JSONObject saved = api.sendAttachmentMessage(17, draft.id, draft.attachment);
        assertTrue(ChatTextReceipt.matches(saved, 17, 2, draft));
        assertFalse(ChatTextReceipt.accept(outbox, saved, 17, 2));
        assertFalse(outbox.fail(draft, ChatOutbox.Failure.RETRYABLE));
        assertTrue(outbox.snapshot(17).isEmpty());

        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            MessageAdapter adapter = new MessageAdapter(2, (id, file) -> {}, ignored -> {});
            adapter.showDrafts(List.of(draft));
            adapter.showDrafts(outbox.snapshot(17));
            adapter.merge(context, List.of(event), 0);
            adapter.merge(context, List.of(saved), 0);
            adapter.merge(context, List.of(event), 61);
            assertEquals(1, adapter.getItemCount());
            assertEquals(61, adapter.getItemId(0));
        });
    }

    @Test public void mismatchedReceiptsCannotAcknowledgeFile() throws Exception {
        ChatOutbox.Draft draft = queue("VIDEO");
        assertFalse(ChatTextReceipt.accept(outbox, receipt(draft), 18, 2));
        assertFalse(ChatTextReceipt.accept(outbox, receipt(draft), 17, 3));
        assertFalse(ChatTextReceipt.accept(outbox, receipt(draft).put("text", "caption"), 17, 2));
        assertFalse(ChatTextReceipt.accept(outbox, receipt(draft).put("type", "IMAGE"), 17, 2));
        JSONObject wrong = receipt(draft);
        JSONObject item = wrong.getJSONArray("attachments").getJSONObject(0);
        for (Object id : List.of("9", 9007199254740993L, JSONObject.NULL)) {
            item.put("fileId", id);
            assertFalse(ChatTextReceipt.accept(outbox, wrong, 17, 2));
        }
        item.put("fileId", ID).put("kind", "IMAGE");
        assertFalse(ChatTextReceipt.accept(outbox, wrong, 17, 2));
        wrong.getJSONArray("attachments").put(item.put("kind", "VIDEO"));
        assertFalse(ChatTextReceipt.accept(outbox, wrong, 17, 2));
        assertSame(draft, outbox.pending(17));
        assertTrue(ChatTextReceipt.accept(outbox, receipt(draft), 17, 2));
    }

    @Test public void missingUploadIsDifferentFromLostMembershipAndConflict() throws Exception {
        ChatOutbox.Draft draft = queue("IMAGE");
        ChatData.ApiError missing = new ChatData.ApiError(404, "NOT_FOUND", "", null);
        for (int status : new int[]{200, 404, 503}) {
            OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
                assertEquals("GET", chain.request().method());
                assertEquals("/api/v1/conversations/17", chain.request().url().encodedPath());
                return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(status).message("fixture")
                        .body(ResponseBody.create("{\"conversationId\":\"17\"}", null)).build();
            }).build();
            ChatData api = new ChatData(URI.create("https://example.invalid"), () -> "current", client);
            assertSame(status == 200 ? ChatOutbox.Failure.ATTACHMENT_MISSING
                            : status == 404 ? ChatOutbox.Failure.UNAVAILABLE : ChatOutbox.Failure.RETRYABLE,
                    ChatTextReceipt.failure(missing, draft, api));
        }
        assertSame(ChatOutbox.Failure.CONFLICT, ChatTextReceipt.failure(
                new ChatData.ApiError(409, "CONFLICT", "", null), draft, null));
        assertSame(ChatOutbox.Failure.GROUP_CLOSED, ChatTextReceipt.failure(
                new ChatData.ApiError(409, "GROUP_CLOSED", "", null), draft, null));
    }
}
