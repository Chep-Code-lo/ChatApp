package com.example.chatapp.chat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Session-scoped. Acknowledged messages live only in the server timeline. */
final class ChatOutbox {
    enum Failure { RETRYABLE, CONFLICT, GROUP_CLOSED, REPLY_MISSING, ATTACHMENT_MISSING, REJECTED, UNAVAILABLE }
    private static final int MAX_TEXT_LENGTH = 4000;
    private final Map<String, Draft> drafts = new LinkedHashMap<>();
    // A pending upload can be attached only once, even if its callback is delivered again after ACK.
    private final Set<String> acceptedUploads = new HashSet<>();
    private long nextLocalId = -2; // RecyclerView reserves -1. Server IDs are positive.

    static final class Draft {
        final long conversation, localId;
        final String id, text, createdAt;
        final ChatReply reply;
        final ChatAttachment attachment;
        final Failure failure;

        private Draft(long conversation, long localId, String id, String text, String createdAt,
                      ChatReply reply, ChatAttachment attachment, Failure failure) {
            this.conversation = conversation;
            this.localId = localId;
            this.id = id;
            this.text = text;
            this.createdAt = createdAt;
            this.reply = reply;
            this.attachment = attachment;
            this.failure = failure;
        }

        private Draft withFailure(Failure reason) {
            return new Draft(conversation, localId, id, text, createdAt, reply, attachment, reason);
        }
    }

    static boolean validText(String text) {
        return text != null && !text.isBlank() && text.codePointCount(0, text.length()) <= MAX_TEXT_LENGTH;
    }

    synchronized Draft queue(long conversation, String text) {
        return queue(conversation, text, null);
    }

    synchronized Draft queue(long conversation, String text, ChatReply reply) {
        if (conversation <= 0 || !validText(text) || (reply != null && reply.messageId <= 0)) {
            throw new IllegalArgumentException("Invalid text message");
        }
        Draft existing = matching(conversation, text, reply);
        if (existing != null) return existing;
        Draft draft = new Draft(conversation, nextLocalId--, UUID.randomUUID().toString(), text,
                Instant.now().toString(), reply, null, null);
        drafts.put(draft.id, draft);
        return draft;
    }

    synchronized Draft queueAttachment(long conversation, ChatAttachment attachment) {
        if (conversation <= 0 || attachment == null || !acceptedUploads.add(attachment.fileId)) return null;
        Draft draft = new Draft(conversation, nextLocalId--, UUID.randomUUID().toString(), null,
                Instant.now().toString(), null, attachment, null);
        drafts.put(draft.id, draft);
        return draft;
    }

    synchronized Draft matching(long conversation, String text) {
        return matching(conversation, text, null);
    }

    synchronized Draft matching(long conversation, String text, ChatReply reply) {
        for (Draft draft : drafts.values()) {
            if (draft.conversation != conversation || draft.attachment != null || !draft.text.equals(text)) continue;
            // Only the target ID goes over the wire. The displayed preview may change.
            if (reply == null ? draft.reply == null
                    : draft.reply != null && draft.reply.messageId == reply.messageId) return draft;
        }
        return null;
    }

    synchronized Draft pending(long conversation) {
        Draft latest = null;
        for (Draft draft : drafts.values()) {
            if (draft.conversation == conversation) latest = draft;
        }
        return latest;
    }

    synchronized List<Draft> snapshot(long conversation) {
        List<Draft> result = new ArrayList<>();
        for (Draft draft : drafts.values()) {
            if (draft.conversation == conversation) result.add(draft);
        }
        return List.copyOf(result);
    }

    synchronized Draft find(String id) {
        return drafts.get(id);
    }

    // Each attempt has distinct object identity but keeps the original UUID and payload.
    synchronized Draft retry(Draft failed) {
        if (failed.failure != Failure.RETRYABLE || drafts.get(failed.id) != failed) return null;
        Draft attempt = failed.withFailure(null);
        drafts.put(attempt.id, attempt);
        return attempt;
    }

    synchronized boolean fail(Draft attempt, Failure reason) {
        return attempt.failure == null && drafts.replace(attempt.id, attempt, attempt.withFailure(reason));
    }

    synchronized boolean acknowledge(long conversation, Draft draft) {
        return conversation == draft.conversation && drafts.remove(draft.id, draft);
    }

    synchronized boolean discard(Draft failed) {
        return failed.failure != null && drafts.remove(failed.id, failed);
    }
}
