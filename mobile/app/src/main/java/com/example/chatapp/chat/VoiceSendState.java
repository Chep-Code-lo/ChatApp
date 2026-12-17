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
            // Match the canonical positive decimal IDs required by attachmentIds.
            try {
                long id = Long.parseLong(result);
                if (id <= 0 || !Long.toString(id).equals(result)) {
                    throw new IOException("Invalid file ID");
                }
            } catch (NumberFormatException invalid) {
                throw new IOException("Invalid file ID", invalid);
            }
            fileId = result;
        }
        return fileId;
    }
}
