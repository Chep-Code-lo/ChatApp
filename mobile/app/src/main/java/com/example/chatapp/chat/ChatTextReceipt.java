package com.example.chatapp.chat;

import org.json.JSONArray;
import org.json.JSONObject;

/** One confirmation rule for text, replies and attachments across REST, WebSocket and history. */
final class ChatTextReceipt {
    private ChatTextReceipt() {}

    static boolean matches(JSONObject message, long conversation, long sender, ChatOutbox.Draft draft) {
        if (message == null || draft == null || draft.conversation != conversation
                || ChatData.id(message, "messageId") == 0
                || ChatData.id(message, "conversationId") != conversation
                || ChatData.id(message.optJSONObject("sender"), "userId") != sender
                || !draft.id.equals(message.optString("clientMessageId"))
                || !message.isNull("forwardedFrom")) {
            return false;
        }
        if (draft.attachment != null) {
            var files = ChatAttachment.fromMessage(message);
            if (files.size() != 1) return false;
            ChatAttachment file = files.get(0);
            return draft.attachment.fileId.equals(file.fileId)
                    && draft.attachment.type.equals(file.type)
                    && message.isNull("text") && message.isNull("replyTo");
        }
        if (!"TEXT".equals(message.optString("type")) || !draft.text.equals(message.opt("text"))) return false;
        if (draft.reply == null) {
            if (!message.isNull("replyTo")) return false;
        } else {
            ChatReply reply = ChatReply.fromMessage(message);
            if (reply == null || reply.messageId != draft.reply.messageId) return false;
        }
        JSONArray files = message.optJSONArray("attachments");
        return files != null && files.length() == 0;
    }

    static boolean accept(ChatOutbox outbox, JSONObject message, long conversation, long sender) {
        if (message == null) return false;
        ChatOutbox.Draft draft = outbox.find(message.optString("clientMessageId"));
        return matches(message, conversation, sender, draft) && outbox.acknowledge(conversation, draft);
    }

    static ChatOutbox.Failure failure(Exception error, ChatOutbox.Draft draft, ChatData data) {
        if ((draft.reply == null && draft.attachment == null) || !(error instanceof ChatData.ApiError)
                || ((ChatData.ApiError) error).status != 404) return failure(error);
        // Missing uploads, missing reply targets and lost membership can all return 404.
        try {
            JSONObject detail = data.getConversation(draft.conversation);
            if (ChatData.id(detail, "conversationId") != draft.conversation) return ChatOutbox.Failure.RETRYABLE;
            return draft.attachment != null ? ChatOutbox.Failure.ATTACHMENT_MISSING : ChatOutbox.Failure.REPLY_MISSING;
        } catch (Exception lookup) {
            return failure(lookup) == ChatOutbox.Failure.UNAVAILABLE
                    ? ChatOutbox.Failure.UNAVAILABLE : ChatOutbox.Failure.RETRYABLE;
        }
    }

    static ChatOutbox.Failure failure(Exception error) {
        if (error instanceof ChatData.ApiError) {
            ChatData.ApiError api = (ChatData.ApiError) error;
            if (api.status == 409) {
                return "GROUP_CLOSED".equals(api.code)
                        ? ChatOutbox.Failure.GROUP_CLOSED : ChatOutbox.Failure.CONFLICT;
            }
            if (api.status == 403 || api.status == 404) return ChatOutbox.Failure.UNAVAILABLE;
            if (api.status == 400) return ChatOutbox.Failure.REJECTED;
        }
        return ChatOutbox.Failure.RETRYABLE;
    }
}
