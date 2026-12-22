package com.example.chatapp.chat;

import java.io.File;
import java.io.IOException;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.LongConsumer;
import org.json.JSONArray;
import org.json.JSONObject;

final class VoiceSendState {
    final String clientId = UUID.randomUUID().toString();
    private String fileId;

    interface Upload {
        String run() throws Exception;
    }

    JSONObject send(ChatData data, long user, String path, boolean shared, File audio,
                    LongConsumer progress, BooleanSupplier active) throws Exception {
        if (!active.getAsBoolean()) throw new IOException("Inactive voice draft");
        JSONObject saved;
        if (shared) {
            String id = uploadedFile(() -> data.uploadVoiceFile(audio, progress));
            // The room can close or the session can change while POST /files is in flight.
            if (!active.getAsBoolean()) throw new IOException("Inactive voice draft");
            try {
                saved = data.sendVoiceMessage(path, clientId, id);
            } catch (ChatData.ApiError failure) {
                // This response is emitted only after the server has ruled out a committed replay.
                if ("VOICE_UPLOAD_MISSING".equals(failure.code)) fileId = null;
                throw failure;
            }
            JSONArray files = saved == null ? null : saved.optJSONArray("attachments");
            JSONObject voice = files != null && files.length() == 1 ? files.optJSONObject(0) : null;
            if (voice == null || !"VOICE".equals(voice.optString("kind")) || !id.equals(voice.optString("fileId"))) {
                throw new IOException("Mismatched voice file");
            }
        } else {
            saved = data.upload(path + "/voice", clientId, audio, progress);
        }
        if (saved == null || !clientId.equals(saved.optString("clientMessageId"))
                || ChatData.id(saved, "messageId") == 0 || !"VOICE".equals(saved.optString("type"))
                || ChatData.id(saved.optJSONObject("sender"), "userId") != user
                || !path.equals("/conversations/" + ChatData.id(saved, "conversationId"))) {
            throw new IOException("Mismatched voice acknowledgement");
        }
        return saved;
    }

    static boolean validFileId(String value) {
        if (value == null) return false;
        try {
            long id = Long.parseLong(value);
            return id > 0 && Long.toString(id).equals(value);
        } catch (NumberFormatException invalid) {
            return false;
        }
    }

    // A retry after an ambiguous message response must reuse both IDs.
    String uploadedFile(Upload upload) throws Exception {
        if (fileId == null) {
            String result = upload.run();
            // Match the canonical positive decimal IDs required by attachmentIds.
            if (!validFileId(result)) throw new IOException("Invalid file ID");
            fileId = result;
        }
        return fileId;
    }
}
