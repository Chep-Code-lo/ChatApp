package com.example.chatapp.chat;

import java.io.IOException;
import java.util.UUID;

final class VoiceSendState {
    final String clientId = UUID.randomUUID().toString();
    private String fileId;

    interface Upload {
        String run() throws Exception;
    }

    // A retry after an ambiguous message response must reuse both IDs.
    String uploadedFile(Upload upload) throws Exception {
        if (fileId == null) {
            String result = upload.run();
            if (result == null || result.isBlank()) throw new IOException("Missing file ID");
            fileId = result;
        }
        return fileId;
    }
}
