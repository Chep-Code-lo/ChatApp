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

    @Test public void directSearchKeepsNumericAnchorsAndNeverAddsBadges() throws JSONException {
        JSONObject user = new JSONObject().put("userId", 9).put("displayName", "Lan");
        JSONObject message = new JSONObject().put("conversationId", 4).put("messageId", 18)
                .put("type", "TEXT").put("sender", user).put("originalText", "Hi");
        ConversationRow person = new ChatDirectoryPage(USERS, page(null, user), item -> "")
                .rows.get(0);
        ConversationRow hit = new ChatDirectoryPage(MESSAGES, page("18", message),
                item -> item.optString("originalText")).rows.get(0);
        assertEquals(9, person.id);
        assertEquals(4, hit.id);
        assertEquals(18, hit.anchor);
        assertEquals(ConversationRow.Type.DIRECT, hit.type);
        assertEquals("Hi", hit.preview);
        assertEquals("", hit.badge());
    }
}
