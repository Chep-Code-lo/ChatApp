package com.example.chatapp.chat;

import java.util.Objects;
import org.json.JSONObject;

/** Snapshot of the one message being quoted. Only its ID belongs in the send request. */
final class ChatReply {
    private static final int MAX_PREVIEW = 100;
    final long messageId;
    final String senderName;
    final String preview;

    ChatReply(long messageId, String senderName, String preview) {
        if (messageId <= 0) throw new IllegalArgumentException("Invalid reply target");
        this.messageId = messageId;
        this.senderName = senderName == null ? "" : senderName;
        String value = preview == null ? "" : preview;
        this.preview = value.codePointCount(0, value.length()) > MAX_PREVIEW
                ? value.substring(0, value.offsetByCodePoints(0, MAX_PREVIEW)) : value;
    }

    static ChatReply fromMessage(JSONObject message) {
        JSONObject quote = message.optJSONObject("replyTo");
        long id = ChatData.id(quote, "messageId");
        if (id == 0 || id == ChatData.id(message, "messageId")
                || !Long.toString(id).equals(quote.optString("messageId"))) return null;
        if (!quote.isNull("conversationId")
                && ChatData.id(quote, "conversationId") != ChatData.id(message, "conversationId")) return null;
        return new ChatReply(id, string(quote, "senderName"), string(quote, "preview"));
    }

    private static String string(JSONObject source, String field) {
        Object value = source.opt(field);
        return value instanceof String ? (String) value : "";
    }

    @Override public boolean equals(Object value) {
        if (!(value instanceof ChatReply)) return false;
        ChatReply other = (ChatReply) value;
        return messageId == other.messageId && senderName.equals(other.senderName) && preview.equals(other.preview);
    }

    @Override public int hashCode() {
        return Objects.hash(messageId, senderName, preview);
    }
}
