package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

public class DirectConversationTest {
    private static JSONObject detail(String... users) throws JSONException {
        JSONArray members = new JSONArray();
        for (String id : users) members.put(new JSONObject().put("userId", id));
        return new JSONObject().put("conversationId", "9007199254740993")
                .put("type", "DIRECT").put("members", members);
    }

    @Test public void preservesLargeIdsAndAcceptsEitherMemberOrder() throws JSONException {
        assertEquals(9007199254740993L, ChatData.directConversationId(detail("8", "12"), 8, 12));
        assertEquals(9007199254740993L, ChatData.directConversationId(detail("12", "8"), 8, 12));
    }

    @Test public void rejectsUnrelatedOrIncompleteConversations() {
        assertThrows(JSONException.class, () -> ChatData.directConversationId(detail("8", "13"), 8, 12));
        assertThrows(JSONException.class, () -> ChatData.directConversationId(detail("12"), 8, 12));
        assertThrows(JSONException.class, () -> ChatData.directConversationId(detail("8", "8"), 8, 12));
        assertThrows(JSONException.class, () -> ChatData.directConversationId(detail("8", "12", "13"), 8, 12));
        assertThrows(JSONException.class, () -> ChatData.directConversationId(
                detail("8", "12").put("type", "GROUP"), 8, 12));
    }

    @Test public void rejectsInvalidIdsAndMissingBody() {
        assertThrows(JSONException.class, () -> ChatData.directConversationId(null, 8, 12));
        for (String id : new String[]{"0", "-1", "bad", "9223372036854775808"}) {
            assertThrows(JSONException.class, () -> ChatData.directConversationId(
                    detail("8", "12").put("conversationId", id), 8, 12));
        }
    }
}
