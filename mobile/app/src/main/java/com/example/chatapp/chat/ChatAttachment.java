package com.example.chatapp.chat;

import java.util.Objects;
import org.json.JSONArray;
import org.json.JSONObject;

/** A single uploaded file. Never retain the picker, its URI or the host Activity in the outbox. */
final class ChatAttachment {
    final String fileId, type, originalName, mimeType, createdAt;
    final long sizeBytes;
    final boolean thumbnailAvailable;

    ChatAttachment(String fileId, String type, String originalName, String mimeType,
                   long sizeBytes, boolean thumbnailAvailable) {
        this(fileId, type, originalName, mimeType, sizeBytes, thumbnailAvailable, "");
    }

    private ChatAttachment(String fileId, String type, String originalName, String mimeType,
                           long sizeBytes, boolean thumbnailAvailable, String createdAt) {
        this.createdAt = createdAt;
        if (!valid(fileId, type)) {
            throw new IllegalArgumentException("Invalid chat attachment");
        }
        this.fileId = fileId;
        this.type = type;
        this.originalName = originalName;
        this.mimeType = mimeType;
        this.sizeBytes = sizeBytes;
        this.thumbnailAvailable = thumbnailAvailable;
    }

    static boolean valid(String fileId, String type) {
        return ("IMAGE".equals(type) || "VIDEO".equals(type) || "FILE".equals(type))
                && VoiceSendState.validFileId(fileId);
    }

    static ChatAttachment fromMessage(JSONObject message) {
        String type = message.optString("type");
        JSONArray files = message.optJSONArray("attachments");
        if (files == null || files.length() != 1) return null;
        JSONObject file = files.optJSONObject(0);
        if (file == null || !type.equals(file.opt("kind")) || !(file.opt("fileId") instanceof String)) return null;
        String id = file.optString("fileId");
        if (!valid(id, type)) return null;
        return new ChatAttachment(id, type, file.isNull("originalName") ? "" : file.optString("originalName"),
                file.isNull("mimeType") ? "" : file.optString("mimeType"), file.optLong("sizeBytes", 0),
                file.optBoolean("thumbnailAvailable", false), message.optString("createdAt"));
    }

    @Override public boolean equals(Object other) {
        if (!(other instanceof ChatAttachment)) return false;
        ChatAttachment that = (ChatAttachment) other;
        return fileId.equals(that.fileId) && type.equals(that.type)
                && Objects.equals(originalName, that.originalName) && Objects.equals(mimeType, that.mimeType)
                && sizeBytes == that.sizeBytes && thumbnailAvailable == that.thumbnailAvailable
                && createdAt.equals(that.createdAt);
    }

    @Override public int hashCode() {
        return Objects.hash(fileId, type, originalName, mimeType, sizeBytes, thumbnailAvailable, createdAt);
    }
}
