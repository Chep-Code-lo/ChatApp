package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.URI;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

public class ChatTextReceiptTest {
    private final ChatOutbox outbox = new ChatOutbox();
    private final ChatOutbox.Draft draft = outbox.queue(17, "  Chào!\n");

    private JSONObject message() throws JSONException {
        return new JSONObject().put("conversationId", "17").put("messageId", "51")
                .put("sender", new JSONObject().put("userId", "2").put("displayName", "An"))
                .put("clientMessageId", draft.id).put("text", draft.text).put("type", "TEXT")
                .put("attachments", new JSONArray()).put("createdAt", "2026-12-18T09:00:00Z");
    }

    @Test public void fullEventConfirmsDuringPostBeforeRestOrTimeout() throws Exception {
        for (boolean loseResponse : new boolean[]{false, true}) {
            ChatOutbox.Draft attempt = outbox.queue(17, draft.text);
            JSONObject event = message().put("clientMessageId", attempt.id);
            OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
                assertSame(attempt, outbox.find(attempt.id));
                assertTrue(ChatTextReceipt.accept(outbox, event, 17, 2));
                if (loseResponse) throw new java.net.SocketTimeoutException("fixture");
                return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(201).message("fixture").body(ResponseBody.create(event.toString(), null)).build();
            }).build();
            ChatData api = new ChatData(URI.create("https://example.invalid"), () -> "fixture", client);
            try {
                JSONObject rest = api.sendTextMessage(17, attempt.id, attempt.text, null);
                assertFalse(loseResponse);
                assertTrue(ChatTextReceipt.matches(rest, 17, 2, attempt));
                assertFalse(ChatTextReceipt.accept(outbox, rest, 17, 2));
            } catch (java.net.SocketTimeoutException timeout) {
                assertTrue(loseResponse);
                assertFalse(outbox.fail(attempt, ChatTextReceipt.failure(timeout)));
            }
            assertTrue(outbox.snapshot(17).isEmpty());
        }
    }

    @Test public void eventFirstConfirmsOnceAndLateNetworkErrorCannotUndoIt() throws Exception {
        JSONObject event = new JSONObject().put("type", "message.created").put("data", message());
        ChatOutbox.Draft other = outbox.queue(17, "new");
        assertTrue(ChatTextReceipt.accept(outbox, event.getJSONObject("data"), 17, 2));
        assertFalse(ChatTextReceipt.accept(outbox, message(), 17, 2));
        assertFalse(outbox.fail(draft, ChatOutbox.Failure.RETRYABLE));
        assertNull(outbox.find(draft.id));
        assertSame(other, outbox.pending(17));
    }

    @Test public void restFirstThenRepeatedEventAndHistoryConfirmOnce() throws Exception {
        assertTrue(ChatTextReceipt.accept(outbox, message(), 17, 2));
        assertFalse(ChatTextReceipt.accept(outbox, message(), 17, 2));
        assertFalse(ChatTextReceipt.accept(outbox, message(), 17, 2));
        assertTrue(outbox.snapshot(17).isEmpty());
    }

    @Test public void historyResolvesLostResponseEvenDuringManualRetry() throws Exception {
        outbox.fail(draft, ChatOutbox.Failure.RETRYABLE);
        ChatOutbox.Draft retry = outbox.retry(outbox.find(draft.id));
        assertTrue(ChatTextReceipt.accept(outbox, message(), 17, 2));
        assertFalse(outbox.fail(retry, ChatOutbox.Failure.RETRYABLE));
        assertTrue(outbox.snapshot(17).isEmpty());
    }

    @Test public void foreignAccountOrIdOnlyNotificationCannotConfirmADraft() throws Exception {
        ChatOutbox otherAccount = new ChatOutbox();
        ChatOutbox.Draft other = otherAccount.queue(17, draft.text);
        assertFalse(ChatTextReceipt.accept(otherAccount, message(), 17, 3));
        assertFalse(ChatTextReceipt.accept(outbox, message(), 17, 3));
        assertFalse(ChatTextReceipt.accept(outbox, message(), 18, 2));
        assertFalse(ChatTextReceipt.accept(outbox, message().put("conversationId", "18"), 17, 2));
        JSONObject ids = new JSONObject().put("messageId", "51").put("conversationId", "17");
        assertFalse(ChatTextReceipt.accept(outbox, ids, 17, 2));
        assertSame(other, otherAccount.pending(17));
        assertSame(draft, outbox.pending(17));
    }

    @Test public void exactPayloadRequiredEvenWithSameUuid() throws Exception {
        assertFalse(ChatTextReceipt.accept(outbox, message().put("text", draft.text.strip()), 17, 2));
        assertFalse(ChatTextReceipt.accept(outbox, message().put("type", "FILE"), 17, 2));
        assertFalse(ChatTextReceipt.accept(outbox, message().put("messageId", "0"), 17, 2));
        assertFalse(ChatTextReceipt.accept(outbox, message().put("replyTo", new JSONObject()), 17, 2));
        assertFalse(ChatTextReceipt.accept(outbox, message().put("forwardedFrom", new JSONObject()), 17, 2));
        assertFalse(ChatTextReceipt.accept(outbox, message().put("attachments", new JSONArray().put("9")), 17, 2));
        assertSame(draft, outbox.pending(17));
    }

    @Test public void onlyTheExactReplyIdConfirmsOnceAcrossRetryEventAndRest() throws Exception {
        ChatReply reply = new ChatReply(9007199254740993L, "An", "Local preview");
        ChatOutbox.Draft first = outbox.queue(17, draft.text, reply);
        JSONObject receipt = message().put("clientMessageId", first.id);
        assertFalse(ChatTextReceipt.accept(outbox, receipt, 17, 2));
        for (Object invalid : new Object[]{JSONObject.NULL, "9007199254740993", new JSONArray(),
                new JSONObject(), new JSONObject().put("messageId", "0"),
                new JSONObject().put("messageId", "9007199254740992"),
                new JSONObject().put("messageId", "invalid")}) {
            assertFalse(ChatTextReceipt.accept(outbox, receipt.put("replyTo", invalid), 17, 2));
        }
        assertSame(first, outbox.find(first.id));
        outbox.fail(first, ChatOutbox.Failure.RETRYABLE);
        ChatOutbox.Draft retry = outbox.retry(outbox.find(first.id));
        receipt.put("replyTo", new JSONObject().put("messageId", Long.toString(reply.messageId))
                .put("senderName", "Renamed").put("preview", "Server preview"));
        assertTrue(ChatTextReceipt.accept(outbox, receipt, 17, 2));
        assertFalse(ChatTextReceipt.accept(outbox, receipt, 17, 2));
        assertFalse(outbox.fail(retry, ChatOutbox.Failure.RETRYABLE));
        assertSame(draft, outbox.pending(17));
    }

    @Test public void plainTextRejectsAnyNonNullReplyEvenWhenMalformed() throws Exception {
        JSONObject receipt = message();
        for (Object reply : new Object[]{"", false, new JSONArray(), new JSONObject().put("messageId", "50")}) {
            assertFalse(ChatTextReceipt.accept(outbox, receipt.put("replyTo", reply), 17, 2));
        }
        assertTrue(ChatTextReceipt.accept(outbox, receipt.put("replyTo", JSONObject.NULL), 17, 2));
        assertFalse(ChatTextReceipt.accept(outbox, message(), 17, 2));
    }

    @Test public void missingReplyChecksTheRoomBeforeTreatingItAsUnavailable() {
        ChatOutbox.Draft attempt = outbox.queue(17, draft.text, new ChatReply(9, "An", "Hi"));
        ChatData.ApiError missing = new ChatData.ApiError(404, "NOT_FOUND", "fixture", null);
        for (int status : new int[]{200, 403, 404, 503}) {
            OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
                assertEquals("GET", chain.request().method());
                assertEquals("/api/v1/conversations/17", chain.request().url().encodedPath());
                return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(status).message("fixture")
                        .body(ResponseBody.create("{\"conversationId\":\"17\"}", null)).build();
            }).build();
            ChatData api = new ChatData(URI.create("https://example.invalid"), () -> "fixture", client);
            ChatOutbox.Failure expected = status == 200 ? ChatOutbox.Failure.REPLY_MISSING
                    : status == 503 ? ChatOutbox.Failure.RETRYABLE : ChatOutbox.Failure.UNAVAILABLE;
            assertSame(expected, ChatTextReceipt.failure(missing, attempt, api));
        }
    }

    @Test public void quotesRejectSelfReferencesAndForeignRoomsAndAllowNullMediaPreviews() throws Exception {
        JSONObject quote = new JSONObject().put("messageId", "51");
        assertNull(ChatReply.fromMessage(message().put("replyTo", quote)));
        quote.put("messageId", "7").put("conversationId", "18");
        assertNull(ChatReply.fromMessage(message().put("replyTo", quote)));
        quote.put("conversationId", "17").put("preview", JSONObject.NULL);
        ChatReply media = ChatReply.fromMessage(message().put("replyTo", quote));
        assertTrue(media.preview.isEmpty());
        assertTrue(media.senderName.isEmpty());
    }

    @Test public void classifiesConflictClosedAndNetworkSeparately() {
        assertEquals(ChatOutbox.Failure.RETRYABLE, ChatTextReceipt.failure(new IOException()));
        assertEquals(ChatOutbox.Failure.CONFLICT, ChatTextReceipt.failure(
                new ChatData.ApiError(409, "CONFLICT", "", null)));
        assertEquals(ChatOutbox.Failure.GROUP_CLOSED, ChatTextReceipt.failure(
                new ChatData.ApiError(409, "GROUP_CLOSED", "", null)));
        assertEquals(ChatOutbox.Failure.UNAVAILABLE, ChatTextReceipt.failure(
                new ChatData.ApiError(404, "NOT_FOUND", "", null)));
    }
}
