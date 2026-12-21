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
        this(source, 0, null, page, preview);
    }

    static ChatDirectoryPage messages(long conversation, Type type, JSONObject page,
                                      Function<JSONObject, String> preview) throws JSONException {
        return new ChatDirectoryPage(Source.MESSAGES, conversation, type, page, preview);
    }

    private ChatDirectoryPage(Source source, long conversation, Type type, JSONObject page,
                              Function<JSONObject, String> preview) throws JSONException {
        if (source == null || (source == Source.MESSAGES && (conversation <= 0 || type == null))) {
            throw new JSONException("Missing directory scope");
        }
        if (page == null) throw new JSONException("Missing directory page");
        JSONArray items = page.getJSONArray("items");
        Object cursor = page.isNull("nextCursor") ? null : page.opt("nextCursor");
        if (cursor != null && (!(cursor instanceof String) || ((String) cursor).isBlank())) {
            throw new JSONException("Invalid directory cursor");
        }
        next = (String) cursor;
        if (!Boolean.valueOf(next != null).equals(page.opt("hasMore"))
                || (items.length() == 0 && next != null)) {
            throw new JSONException("Inconsistent directory cursor");
        }
        List<ConversationRow> decoded = new ArrayList<>(items.length());
        long previous = 0;
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            if (source == Source.CONVERSATIONS) {
                decoded.add(conversation(item, preview));
            } else if (source == Source.USERS) {
                decoded.add(new ConversationRow(source, Type.DIRECT, id(item, "userId"), 0,
                        item.getString("displayName"), "", "", 0, ChatData.id(item, "avatarFileId")));
            } else {
                long anchor = id(item, "messageId");
                if (id(item, "conversationId") != conversation || (i > 0 && anchor >= previous)) {
                    throw new JSONException("Unexpected search conversation or message order");
                }
                JSONObject sender = item.getJSONObject("sender");
                long senderId = id(sender, "userId");
                Object name = sender.opt("displayName");
                if (!(name instanceof String) || ((String) name).isBlank()) {
                    throw new JSONException("Missing sender name");
                }
                decoded.add(new ConversationRow(source, type, conversation, anchor,
                        (String) name, preview.apply(item), time(item), 0, ChatData.id(sender, "avatarFileId"), senderId));
                previous = anchor;
            }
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
        // Older servers omit lastCall. New servers include it only when it supersedes the text.
        JSONObject call = item.optJSONObject("lastCall");
        String ended = call == null ? "" : MessageDisplay.time(call.optString("endedAt"), ZoneId.systemDefault());
        JSONObject latest = ended.isEmpty() ? last : call;
        return new ConversationRow(Source.CONVERSATIONS, type, conversation, 0, item.getString("name"),
                latest == null ? "" : preview.apply(latest), ended.isEmpty() ? time(last) : ended, item.getLong("unreadCount"),
                ChatData.id(item, "avatarFileId"));
    }

    private static String time(JSONObject message) {
        return message == null ? "" : MessageDisplay.time(message.optString("createdAt"), ZoneId.systemDefault());
    }

    private static long id(JSONObject item, String key) throws JSONException {
        // Android's getLong can round decimal strings above 2^53.
        long value = ChatData.id(item, key);
        if (value == 0 || !Long.toString(value).equals(item.optString(key))) {
            throw new JSONException("Invalid " + key);
        }
        return value;
    }
}
