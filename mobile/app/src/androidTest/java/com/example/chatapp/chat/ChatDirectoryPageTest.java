package com.example.chatapp.chat;

import static com.example.chatapp.chat.ChatDirectoryQuery.Source.CONVERSATIONS;
import static com.example.chatapp.chat.ChatDirectoryQuery.Source.MESSAGES;
import static com.example.chatapp.chat.ChatDirectoryQuery.Source.USERS;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

public class ChatDirectoryPageTest {
    private static JSONObject summary(String id, String type, long unread) throws JSONException {
        return new JSONObject().put("conversationId", id).put("type", type)
                .put("name", "An").put("lastMessage", JSONObject.NULL).put("unreadCount", unread);
    }

    private static JSONObject page(String next, JSONObject... items) throws JSONException {
        JSONArray array = new JSONArray();
        for (JSONObject item : items) array.put(item);
        return new JSONObject().put("items", array).put("hasMore", next != null)
                .put("nextCursor", next == null ? JSONObject.NULL : next);
    }

    @Test public void decodesMixedPageWithOpaqueCursorAndLargeIds() throws JSONException {
        JSONObject direct = summary("9007199254740993", "DIRECT", 0);
        JSONObject group = summary("21", "GROUP", 141).put("lastMessage", new JSONObject()
                .put("conversationId", "21").put("text", "Hi").put("type", "TEXT")
                .put("createdAt", "2026-12-17T18:15:45Z"));
        ChatDirectoryPage result = new ChatDirectoryPage(CONVERSATIONS, page("abc+/=", direct, group),
                item -> item.optString("text"));
        assertEquals("abc+/=", result.next);
        assertEquals(2, result.rows.size());
        ConversationRow a = result.rows.get(0);
        assertEquals(ConversationRow.Type.DIRECT, a.type);
        assertEquals(9007199254740993L, a.id);
        assertEquals("", a.preview);
        assertEquals("", a.time);
        assertEquals("", a.badge());
        ConversationRow b = result.rows.get(1);
        assertEquals(ConversationRow.Type.GROUP, b.type);
        assertEquals("An", b.title);
        assertEquals("Hi", b.preview);
        assertEquals(141, b.unread);
        assertEquals("99+", b.badge());
    }

    @Test public void callPreviewUsesEndTimeWithOrWithoutOlderTextAndPreservesUnread() throws JSONException {
        String end = "2026-12-17T18:19:45Z";
        JSONObject call = new JSONObject().put("media", "VIDEO").put("endedAt", end)
                .put("status", "CANCELLED").put("callerId", "5");
        JSONObject direct = summary("4", "DIRECT", 1).put("lastMessage", message(19)).put("lastCall", call);
        JSONObject group = summary("6", "GROUP", 0).put("lastCall", call);
        ChatDirectoryPage result = new ChatDirectoryPage(CONVERSATIONS, page(null, direct, group),
                item -> item.optString("media", item.optString("text")));
        for (ConversationRow row : result.rows) {
            assertEquals("VIDEO", row.preview);
            assertEquals(ChatActivity.time(end), row.time);
        }
        assertEquals(1, result.rows.get(0).unread);
        assertEquals(0, result.rows.get(1).unread);
        direct.remove("lastCall");
        assertEquals("Hi", ChatDirectoryPage.conversation(direct, item -> item.optString("text")).preview);
    }

    @Test public void emptyLastPageStopsPagination() throws JSONException {
        ChatDirectoryPage result = new ChatDirectoryPage(CONVERSATIONS, page(null), item -> "");
        assertTrue(result.rows.isEmpty());
        assertNull(result.next);
    }

    @Test public void rejectsWrongConversationOrInvalidPageBeforeMovingCursor() throws JSONException {
        JSONObject group = summary("1", "GROUP", 3);
        assertThrows(JSONException.class, () -> new ChatDirectoryPage(CONVERSATIONS,
                page("cursor", group, summary("2", "UNKNOWN", 0)), item -> ""));
        assertThrows(JSONException.class, () -> new ChatDirectoryPage(CONVERSATIONS,
                page(null, group).put("hasMore", true), item -> ""));
        assertThrows(JSONException.class, () -> new ChatDirectoryPage(CONVERSATIONS,
                page(null, summary("0", "DIRECT", 1)), item -> ""));
        group.put("lastMessage", new JSONObject().put("conversationId", "2"));
        assertThrows(JSONException.class, () -> new ChatDirectoryPage(CONVERSATIONS,
                page(null, group), item -> ""));
    }

    private static JSONObject message(Object id) throws JSONException {
        JSONObject user = new JSONObject().put("userId", 9).put("displayName", "Lan");
        return new JSONObject().put("conversationId", 4).put("messageId", id)
                .put("type", "TEXT").put("sender", user).put("text", "Hi")
                .put("createdAt", "2026-12-17T18:15:45Z");
    }

    private static ChatDirectoryPage hits(JSONObject page) throws JSONException {
        return ChatDirectoryPage.messages(4, ConversationRow.Type.DIRECT, page, item -> item.optString("text"));
    }

    @Test public void directHitsRequireScopeAndNeverAddBadges() throws JSONException {
        JSONObject message = message(18).put("unreadCount", 17);
        JSONObject user = message.getJSONObject("sender");
        ConversationRow person = new ChatDirectoryPage(USERS, page(null, user), item -> "")
                .rows.get(0);
        assertThrows(JSONException.class, () -> new ChatDirectoryPage(MESSAGES, page(null, message), item -> ""));
        assertThrows(JSONException.class, () -> ChatDirectoryPage.messages(0, ConversationRow.Type.DIRECT,
                page(null), item -> ""));
        assertThrows(JSONException.class, () -> ChatDirectoryPage.messages(4, null, page(null), item -> ""));
        ConversationRow hit = hits(page(null, message)).rows.get(0);
        assertEquals(9, person.id);
        assertEquals(MESSAGES, hit.source);
        assertEquals(4, hit.id);
        assertEquals(18, hit.anchor);
        assertEquals(ConversationRow.Type.DIRECT, hit.type);
        assertEquals("Lan", hit.title);
        assertEquals("Hi", hit.preview);
        assertEquals("", hit.badge());
        assertTrue(hits(page(null)).rows.isEmpty());
    }

    @Test public void groupHitsPreserveExactIdsOrderPreviewAndOpaqueCursor() throws JSONException {
        long conversation = 9007199254740993L;
        JSONObject one = message("9007199254740995").put("conversationId", Long.toString(conversation));
        JSONObject two = message(9007199254740994L).put("conversationId", conversation).put("type", "IMAGE");
        ChatDirectoryPage result = ChatDirectoryPage.messages(conversation, ConversationRow.Type.GROUP,
                page("a+/=&", one, two), item -> item.optString("type") + " " + item.optString("text"));
        assertEquals("a+/=&", result.next);
        assertEquals(2, result.rows.size());
        assertEquals(9007199254740995L, result.rows.get(0).anchor);
        ConversationRow hit = result.rows.get(1);
        assertEquals(9007199254740994L, hit.anchor);
        assertEquals(conversation, hit.id);
        assertEquals(ConversationRow.Type.GROUP, hit.type);
        assertEquals("IMAGE Hi", hit.preview);
        assertEquals("", hit.badge());
    }

    @Test public void rejectsForeignDuplicateUnorderedAndMalformedMessageIds() {
        assertThrows(JSONException.class, () -> hits(page(null, message(4), message(3).put("conversationId", 5))));
        assertThrows(JSONException.class, () -> hits(page(null, message(4), message("4"))));
        assertThrows(JSONException.class, () -> hits(page(null, message(4), message(5))));
        for (Object id : new Object[]{0, -1, "1.5", 1.5, "9223372036854775808", JSONObject.NULL}) {
            assertThrows(JSONException.class, () -> hits(page(null, message(id))));
        }
    }

    @Test public void rejectsMissingSenderDetailsAndMalformedSearchCursors() throws JSONException {
        JSONObject hit = message(7);
        assertThrows(JSONException.class, () -> hits(page("cursor")));
        assertThrows(JSONException.class, () -> hits(page(" ", hit)));
        assertThrows(JSONException.class, () -> hits(page("cursor", hit).put("nextCursor", 7)));
        assertThrows(JSONException.class, () -> hits(page("cursor", hit).put("hasMore", false)));
        assertThrows(JSONException.class, () -> hits(page(null, hit).put("hasMore", "false")));
        assertThrows(JSONException.class, () -> hits(page(null, hit).put("hasMore", true)));
        JSONObject sender = hit.getJSONObject("sender");
        sender.put("userId", 0);
        assertThrows(JSONException.class, () -> hits(page(null, hit)));
        sender.put("userId", "9").put("displayName", " ");
        assertThrows(JSONException.class, () -> hits(page(null, hit)));
        sender.put("displayName", JSONObject.NULL);
        assertThrows(JSONException.class, () -> hits(page(null, hit)));
    }
}
