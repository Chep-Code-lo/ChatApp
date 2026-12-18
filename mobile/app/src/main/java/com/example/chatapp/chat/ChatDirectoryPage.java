package com.example.chatapp.chat;

import com.example.chatapp.chat.ChatDirectoryQuery.Source;
import com.example.chatapp.chat.ConversationRow.Type;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Decode a whole page before committing any rows or moving its cursor. */
final class ChatDirectoryPage {
    final List<ConversationRow> rows;
    final String next;

    ChatDirectoryPage(Source source, JSONObject page, Function<JSONObject, String> preview)
            throws JSONException {
        if (page == null) throw new JSONException("Missing directory page");
        JSONArray items = page.getJSONArray("items");
        next = ChatData.cursor(page);
        if (page.getBoolean("hasMore") != (next != null)) {
            throw new JSONException("Inconsistent directory cursor");
        }
        List<ConversationRow> decoded = new ArrayList<>(items.length());
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            decoded.add(source == Source.CONVERSATIONS
                    ? conversation(item, preview) : directResult(source, item, preview));
        }
        rows = List.copyOf(decoded);
    }

    static ConversationRow conversation(JSONObject item, Function<JSONObject, String> preview)
            throws JSONException {
        Type type;
        switch (item.getString("type")) {
            case "DIRECT": type = Type.DIRECT; break;
            case "GROUP": type = Type.GROUP; break;
            default: throw new JSONException("Unknown conversation type");
        }
        if (item.isNull("name") || item.getString("name").isBlank()) {
            throw new JSONException("Missing conversation name");
        }
        long conversation = id(item, "conversationId");
        JSONObject last = item.isNull("lastMessage") ? null : item.getJSONObject("lastMessage");
        if (last != null && id(last, "conversationId") != conversation) {
            throw new JSONException("Mismatched last message");
        }
        return new ConversationRow(Source.CONVERSATIONS, type, conversation, 0, item.getString("name"),
                last == null ? "" : preview.apply(last), time(last), item.getLong("unreadCount"));
    }

    // Only the two legacy search sources return people and numeric message anchors.
    private static ConversationRow directResult(Source source, JSONObject item,
                                                 Function<JSONObject, String> preview) throws JSONException {
        boolean message = source == Source.MESSAGES;
        JSONObject person = message ? item.getJSONObject("sender") : item;
        return new ConversationRow(source, Type.DIRECT, id(item, message ? "conversationId" : "userId"),
                message ? id(item, "messageId") : 0, person.getString("displayName"),
                message ? preview.apply(item) : "", message ? time(item) : "", 0);
    }

    private static String time(JSONObject message) {
        return message == null ? "" : MessageDisplay.time(message.optString("createdAt"), ZoneId.systemDefault());
    }

    private static long id(JSONObject item, String key) throws JSONException {
        // Android's getLong can round decimal strings above 2^53.
        try {
            long value = Long.parseLong(item.getString(key));
            if (value > 0) return value;
        } catch (NumberFormatException invalid) {
            throw new JSONException("Malformed " + key);
        }
        throw new JSONException("Invalid " + key);
    }
}
