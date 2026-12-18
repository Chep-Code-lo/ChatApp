package com.example.chatapp.chat;

import java.io.IOException;
import java.util.UUID;

final class VoiceSendState {
    final String clientId = UUID.randomUUID().toString();
    private String fileId;

    interface Upload {
        String run() throws Exception;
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
