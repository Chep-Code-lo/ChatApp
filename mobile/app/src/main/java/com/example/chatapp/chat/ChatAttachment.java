package com.example.chatapp.chat;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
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

    static List<ChatAttachment> fromMessage(JSONObject message) {
        JSONArray files = message.optJSONArray("attachments");
        if (files == null || files.length() == 0 || files.length() > 10) return List.of();
        List<ChatAttachment> result = new ArrayList<>(files.length());
        Set<String> seen = new HashSet<>();
        for (int i = 0; i < files.length(); i++) {
            ChatAttachment file = parse(message, files.optJSONObject(i));
            if (file == null || !seen.add(file.fileId)) return List.of();
            result.add(file);
        }
        return List.copyOf(result);
    }

    private static ChatAttachment parse(JSONObject message, JSONObject file) {
        String type = message.optString("type");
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
