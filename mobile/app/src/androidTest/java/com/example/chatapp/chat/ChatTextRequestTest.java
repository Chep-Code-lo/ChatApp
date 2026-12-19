package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

public class ChatTextRequestTest {
    private static final String UUID = "1da7fb93-19b1-4f15-9892-df186209aafe";
    private static final String RECEIPT = "{\"messageId\":\"51\",\"clientMessageId\":\"" + UUID + "\"}";
    private final List<Request> requests = new ArrayList<>();

    // Return a fixture before OkHttp can resolve a host or open a connection.
    private ChatData offline(int status, String body) {
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            requests.add(chain.request());
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(status).message("fixture").body(ResponseBody.create(body, null)).build();
        }).build();
        return new ChatData(URI.create("https://example.invalid/api/v1/"), () -> "fixture", client);
    }

    private String payload(int index) throws IOException {
        Buffer buffer = new Buffer();
        requests.get(index).body().writeTo(buffer);
        return buffer.readUtf8();
    }

    @Test public void createAndReplaySendIdenticalTextAndUuidToSharedRoute() throws Exception {
        String text = "  Chào \uD83D\uDE03\n\"đây\"  ";
        for (int status : new int[]{201, 200}) {
            JSONObject saved = offline(status, RECEIPT).sendTextMessage(17, UUID, text, null);
            assertEquals("51", saved.getString("messageId"));
            assertEquals(UUID, saved.getString("clientMessageId"));
        }
        assertEquals(2, requests.size());
        for (Request request : requests) {
            assertEquals("POST", request.method());
            assertEquals("https://example.invalid/api/v1/conversations/17/messages", request.url().toString());
            assertEquals("Bearer fixture", request.header("Authorization"));
        }
        assertEquals(payload(0), payload(1));
        JSONObject body = new JSONObject(payload(0));
        assertEquals(4, body.length());
        assertEquals(UUID, body.getString("clientMessageId"));
        assertEquals("TEXT", body.getString("type"));
        assertEquals(text, body.getString("text"));
        assertEquals(0, body.getJSONArray("attachmentIds").length());
        assertFalse(body.has("replyToMessageId"));
    }

    @Test public void replyAndUnicodeLimitPreserveExactValues() throws Exception {
        ChatData data = offline(201, RECEIPT);
        String limit = "\uD83D\uDE03".repeat(4000);
        long reply = 9007199254740993L;
        data.sendTextMessage(17, UUID, limit, reply);
        JSONObject body = new JSONObject(payload(0));
        assertEquals(reply, body.getLong("replyToMessageId"));
        assertEquals(limit, body.getString("text"));
        assertThrows(IllegalArgumentException.class, () -> data.sendTextMessage(17, UUID, limit + "a", reply));
        assertThrows(IllegalArgumentException.class, () -> data.sendTextMessage(17, UUID, " \n", null));
        assertThrows(IllegalArgumentException.class, () -> data.sendTextMessage(17, UUID, "ok", 0L));
        assertThrows(IllegalArgumentException.class, () -> data.sendTextMessage(17, "bad", "ok", null));
        assertEquals(1, requests.size());
    }

    @Test public void conflictKeepsServerCodeWithoutAutomaticResend() {
        for (String code : new String[]{"CONFLICT", "GROUP_CLOSED"}) {
            ChatData data = offline(409, "{\"error\":{\"code\":\"" + code + "\",\"message\":\"fixture\"}}");
            ChatData.ApiError error = assertThrows(ChatData.ApiError.class,
                    () -> data.sendTextMessage(17, UUID, "ok", null));
            assertEquals(409, error.status);
            assertEquals(code, error.code);
        }
        assertEquals(2, requests.size());
    }

    @Test public void unexpectedSuccessOrMalformedReceiptCannotAcknowledgeText() {
        assertThrows(IOException.class, () -> offline(202, RECEIPT).sendTextMessage(17, UUID, "ok", null));
        assertThrows(IOException.class, () -> offline(204, "").sendTextMessage(17, UUID, "ok", null));
        assertThrows(JSONException.class, () -> offline(201, "").sendTextMessage(17, UUID, "ok", null));
    }
}
