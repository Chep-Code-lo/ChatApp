package com.example.chatapp.chat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Validate shared history before rendering any item or advancing the cursors. */
final class ChatHistoryPage {
    final Detail detail;
    final List<JSONObject> messages;
    final String next, sync;
    final long oldest, newest;

    ChatHistoryPage(Detail detail, long conversation, JSONObject page, boolean after) throws JSONException {
        if (page == null) throw new JSONException("Missing message history");
        this.detail = detail;
        JSONArray items = page.getJSONArray("items");
        next = ChatData.cursor(page);
        sync = ChatData.syncCursor(page);
        if (page.getBoolean("hasMore") != (next != null)
                || (items.length() == 0 ? next != null || sync != null : sync == null)) {
            throw new JSONException("Inconsistent message cursors");
        }

        List<JSONObject> decoded = new ArrayList<>(items.length());
        long first = 0, previous = 0;
        for (int i = 0; i < items.length(); i++) {
            JSONObject message = items.getJSONObject(i);
            long id = ChatData.id(message, "messageId");
            if (id == 0 || ChatData.id(message, "conversationId") != conversation
                    || ChatData.id(message.getJSONObject("sender"), "userId") == 0) {
                throw new JSONException("Invalid history message");
            }
            if (i == 0) first = id;
            else if (after ? id <= previous : id >= previous) {
                throw new JSONException("Unexpected message order");
            }
            previous = id;
            decoded.add(message);
        }
        messages = List.copyOf(decoded);
        oldest = after ? first : previous;
        newest = after ? previous : first;
    }

    static final class Detail {
        final String name;
        final String unreadToken;
        final long unreadCount;
        final int memberCount;
        final long myRead, peerRead, peerId, avatarId;

        Detail(JSONObject info, long conversation, long user, boolean group) throws JSONException {
            if (info == null || ChatData.id(info, "conversationId") != conversation
                    || !(group ? "GROUP" : "DIRECT").equals(info.optString("type"))
                    || info.isNull("name") || info.getString("name").isBlank()) {
                throw new JSONException("Invalid conversation detail");
            }
            name = info.getString("name");
            unreadToken = info.optString("unreadToken", null);
            unreadCount = Math.max(0, info.optLong("unreadCount"));
            avatarId = ChatData.id(info, "avatarFileId");
            JSONArray members = info.getJSONArray("members");
            memberCount = members.length();
            Set<Long> ids = new HashSet<>();
            long mine = 0, peer = 0, other = 0;
            for (int i = 0; i < memberCount; i++) {
                JSONObject member = members.getJSONObject(i);
                long id = ChatData.id(member, "userId");
                long read = ChatData.id(member, "lastReadMessageId");
                if (id == 0 || !ids.add(id) || (read == 0 && !member.isNull("lastReadMessageId"))) {
                    throw new JSONException("Invalid conversation member");
                }
                if (id == user) mine = read;
                else if (!group) {
                    other = id;
                    peer = read;
                }
            }
            if (!ids.contains(user) || (!group && memberCount != 2)) {
                throw new JSONException("Unexpected conversation membership");
            }
            myRead = mine;
            peerId = other;
            peerRead = peer;
        }
    }
}
