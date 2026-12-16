package com.example.chatapp.chat;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

final class ChatOutbox {

    private static final int MAX_TEXT_LENGTH = 4000;

    private final Map<Long, Draft> drafts = new HashMap<>();

    static final class Draft {

        final String id;
        final String text;

        private Draft(String text) {
            this.id = UUID.randomUUID().toString();
            this.text = text;
        }
    }

    synchronized Draft queue(long conversationId, String text) {
        if (conversationId <= 0) {
            throw new IllegalArgumentException("Invalid conversation ID");
        }

        if (text == null || text.isBlank() || text.length() > MAX_TEXT_LENGTH) {
            throw new IllegalArgumentException("Invalid message text");
        }

        Draft existing = drafts.get(conversationId);

        if (existing != null && existing.text.equals(text)) {
            return existing;
        }

        Draft draft = new Draft(text);
        drafts.put(conversationId, draft);

        return draft;
    }

    synchronized Draft pending(long conversationId) {
        return drafts.get(conversationId);
    }

    synchronized void acknowledge(long conversationId, Draft draft) {
        drafts.remove(conversationId, draft);
    }
}
