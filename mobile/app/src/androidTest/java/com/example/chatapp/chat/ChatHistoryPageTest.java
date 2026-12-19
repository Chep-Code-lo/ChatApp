package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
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
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

public class ChatHistoryPageTest {
    private static final long LARGE = 9007199254740993L;

    private static JSONObject member(long user, long read) throws JSONException {
        return new JSONObject().put("userId", Long.toString(user))
                .put("lastReadMessageId", read == 0 ? JSONObject.NULL : Long.toString(read));
    }

    private static JSONObject detail(String type, JSONObject... members) throws JSONException {
        JSONArray array = new JSONArray();
        for (JSONObject member : members) array.put(member);
        return new JSONObject().put("conversationId", "17").put("type", type)
                .put("name", "An").put("members", array);
    }

    @Test public void directSeparatesLocalAndPeerMarkersRegardlessOfOrder() throws Exception {
        JSONObject info = detail("DIRECT", member(8, LARGE), member(2, 13));
        var view = new ChatHistoryPage.Detail(info, 17, 2, false);
        assertEquals("An", view.name);
        assertEquals(13, view.myRead);
        assertEquals(8, view.peerId);
        assertEquals(LARGE, view.peerRead);
        var reverse = new ChatHistoryPage.Detail(info, 17, 8, false);
        assertEquals(LARGE, reverse.myRead);
        assertEquals(13, reverse.peerRead);
    }

    @Test public void groupDoesNotTreatAnyMemberAsTheDirectPeer() throws Exception {
        JSONObject info = detail("GROUP", member(2, 0), member(4, 14), member(5, 33));
        var view = new ChatHistoryPage.Detail(info, 17, 2, true);
        assertEquals(3, view.memberCount);
        assertEquals(0, view.peerId);
        assertEquals(0, view.myRead);
        assertEquals(0, view.peerRead);
        assertThrows(JSONException.class, () -> new ChatHistoryPage.Detail(info, 17, 2, false));
        assertThrows(JSONException.class, () -> new ChatHistoryPage.Detail(info, 17, 6, true));
    }

    @Test public void rejectsWrongConversationOrInvalidDirectMembership() throws Exception {
        JSONObject info = detail("DIRECT", member(2, 0), member(4, 14));
        assertThrows(JSONException.class, () -> new ChatHistoryPage.Detail(info, 18, 2, false));
        assertThrows(JSONException.class, () -> new ChatHistoryPage.Detail(info, 17, 5, false));
        assertThrows(JSONException.class, () -> new ChatHistoryPage.Detail(
                detail("DIRECT", member(2, 0), member(2, 0)), 17, 2, false));
        assertThrows(JSONException.class, () -> new ChatHistoryPage.Detail(
                detail("DIRECT", member(2, 0)), 17, 2, false));
    }

    private static JSONObject page(long... ids) throws JSONException {
        JSONArray items = new JSONArray();
        for (long id : ids) {
            items.put(new JSONObject().put("conversationId", "17").put("messageId", Long.toString(id))
                    .put("sender", new JSONObject().put("userId", "2")).put("type", "TEXT"));
        }
        return new JSONObject().put("items", items).put("nextCursor", JSONObject.NULL)
                .put("hasMore", false).put("syncCursor", ids.length == 0 ? JSONObject.NULL : "sync");
    }

    @Test public void validatesOrderAndPreservesExactIdsInBothDirections() throws Exception {
        JSONObject latest = page(LARGE, LARGE - 1).put("hasMore", true).put("nextCursor", "opaque+/=");
        var older = new ChatHistoryPage(null, 17, latest, false);
        assertEquals(LARGE, older.newest);
        assertEquals(LARGE - 1, older.oldest);
        assertEquals("opaque+/=", older.next);
        var newer = new ChatHistoryPage(null, 17, page(25, 30), true);
        assertEquals(30, newer.newest);
        assertEquals(25, newer.oldest);
        assertNull(new ChatHistoryPage(null, 17, page(), true).sync);
        assertThrows(JSONException.class, () -> new ChatHistoryPage(null, 17, latest, true));
        assertThrows(JSONException.class, () -> new ChatHistoryPage(null, 17, page(25, 30), false));
    }

    @Test public void malformedOrForeignPageCannotAdvanceSync() throws Exception {
        assertThrows(JSONException.class, () -> new ChatHistoryPage(null, 18, page(13), false));
        assertThrows(JSONException.class, () -> new ChatHistoryPage(null, 17, page(3, 3), false));
        assertThrows(JSONException.class, () -> new ChatHistoryPage(null, 17,
                page(3).put("syncCursor", JSONObject.NULL), false));
        assertThrows(JSONException.class, () -> new ChatHistoryPage(null, 17,
                page(3).put("hasMore", true), false));
        JSONObject broken = page(3);
        broken.getJSONArray("items").put(JSONObject.NULL);
        assertThrows(JSONException.class, () -> new ChatHistoryPage(null, 17, broken, false));
    }

    // The interceptor never calls proceed(), so these tests do not contact a server.
    private static ChatData offline(List<Request> requests, int status) {
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> {
            requests.add(chain.request());
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(status).message("fixture")
                    .body(ResponseBody.create(status == 204 ? "" : "{}", null)).build();
        }).build();
        return new ChatData(URI.create("https://example.invalid"), () -> "fixture", client);
    }

    @Test public void sharedGetUsesOnlyOneEncodedCursorAndLimitThirty() throws Exception {
        List<Request> requests = new ArrayList<>();
        ChatData data = offline(requests, 200);
        data.getConversation(17);
        data.getMessages(17, null, null);
        data.getMessages(17, "a+/=&", null);
        data.getMessages(17, null, "b+/=&");
        assertThrows(IllegalArgumentException.class, () -> data.getMessages(17, "a", "b"));
        assertEquals(4, requests.size());
        String root = "https://example.invalid/api/v1/conversations/17";
        assertEquals(root, requests.get(0).url().toString());
        assertEquals(root + "/messages?limit=30", requests.get(1).url().toString());
        assertEquals(root + "/messages?limit=30&before=a%2B%2F%3D%26", requests.get(2).url().toString());
        assertEquals(root + "/messages?limit=30&after=b%2B%2F%3D%26", requests.get(3).url().toString());
        for (Request request : requests) assertEquals("GET", request.method());
    }

    @Test public void sharedReadRequiresPutWithLastReadIdAndNoContent() throws Exception {
        List<Request> requests = new ArrayList<>();
        offline(requests, 204).markRead(17, LARGE);
        Request read = requests.get(0);
        assertEquals("PUT", read.method());
        assertEquals("/api/v1/conversations/17/read", read.url().encodedPath());
        Buffer buffer = new Buffer();
        read.body().writeTo(buffer);
        assertEquals("{\"lastReadMessageId\":9007199254740993}", buffer.readUtf8());
        assertThrows(IOException.class, () -> offline(requests, 200).markRead(17, 25));
        ChatData.ApiError missing = assertThrows(ChatData.ApiError.class,
                () -> offline(requests, 404).markRead(17, 25));
        assertEquals(404, missing.status);
    }
}
