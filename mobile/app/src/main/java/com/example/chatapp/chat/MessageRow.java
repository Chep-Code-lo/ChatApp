package com.example.chatapp.chat;

import java.util.List;

final class MessageRow {
    enum Delivery { PENDING, SENT, FAILED }

    final long id;
    final long timestamp;
    final boolean videoCall;
    final boolean own;
    final String sender;
    long senderId;
    final String body;
    final String time;
    final String day;
    final boolean playable;
    final long durationMs;
    final String fileId;
    final List<ChatAttachment> attachments;
    final boolean textMessage;
    final ContactCard contact;
    final String forwardedBy;
    final ChatReply reply;
    final ChatOutbox.Draft draft;
    final Delivery delivery;

    MessageRow(long id, boolean own, String sender, String body, String time, boolean playable) {
        this(id, own, sender, body, time, playable, null);
    }

    MessageRow(long id, boolean own, String sender, String body, String time, boolean playable, String fileId) {
        this(id, own, sender, body, time, playable, fileId, null);
    }

    MessageRow(long id, boolean own, String sender, String body, String time, boolean playable, String fileId,
               ChatReply reply) {
        this(id, own, sender, body, time, playable, fileId, reply, List.of(), !playable, null, "", false);
    }

    MessageRow(long id, boolean own, String sender, String body, String time, boolean playable, String fileId,
               ChatReply reply, List<ChatAttachment> attachments, boolean textMessage, String forwardedBy, String createdAt, boolean videoCall) {
        this(id, own, sender, body, time, playable, fileId, reply, attachments, textMessage,
                forwardedBy, createdAt, videoCall, 0);
    }

    MessageRow(long id, boolean own, String sender, String body, String time, boolean playable, String fileId,
               ChatReply reply, List<ChatAttachment> attachments, boolean textMessage, String forwardedBy,
               String createdAt, boolean videoCall, long durationMs) {
        this.durationMs = Math.max(0, durationMs);
        this.day = MessageDisplay.day(createdAt, java.time.ZoneId.systemDefault());
        this.timestamp = timestamp(createdAt);
        this.videoCall = videoCall;
        this.contact = textMessage && id > 0 && attachments.isEmpty() ? ContactCard.parse(body) : null;
        this.textMessage = textMessage && contact == null;
        this.forwardedBy = forwardedBy;
        this.attachments = List.copyOf(attachments);
        this.reply = reply;
        this.draft = null;
        this.delivery = Delivery.SENT;
        this.fileId = fileId;
        this.id = id;
        this.own = own;
        this.sender = sender;
        this.body = body;
        this.time = time;
        this.playable = playable;
    }

    private static long timestamp(String value) {
        try {
            return java.time.Instant.parse(value).toEpochMilli();
        } catch (java.time.DateTimeException invalid) {
            return 0;
        }
    }

    MessageRow(ChatOutbox.Draft draft, String time) {
        this.durationMs = 0;
        this.timestamp = timestamp(draft.createdAt);
        this.videoCall = false;
        this.day = MessageDisplay.day(draft.createdAt, java.time.ZoneId.systemDefault());
        this.textMessage = false;
        this.forwardedBy = null;
        this.contact = null;
        this.draft = draft;
        this.attachments = draft.attachment == null ? List.of() : List.of(draft.attachment);
        this.reply = draft.reply;
        this.delivery = draft.failure == null ? Delivery.PENDING : Delivery.FAILED;
        this.id = draft.localId;
        this.own = true;
        this.sender = "";
        this.body = draft.text == null ? "" : draft.text;
        this.time = time;
        this.playable = false;
        this.fileId = null;
    }

    String preview() {
        if (!body.isBlank() || attachments.isEmpty()) return body;
        String name = attachments.get(0).originalName;
        return name == null ? "" : name;
    }

    boolean sameContent(MessageRow other) {
        return draft == other.draft && durationMs == other.durationMs && videoCall == other.videoCall
                && own == other.own && playable == other.playable && sender.equals(other.sender)
                && body.equals(other.body) && day.equals(other.day) && time.equals(other.time) && textMessage == other.textMessage
                && java.util.Objects.equals(forwardedBy, other.forwardedBy)
                && java.util.Objects.equals(reply, other.reply)
                && attachments.equals(other.attachments)
                && java.util.Objects.equals(fileId, other.fileId);
    }

    boolean isRead(long readThrough) {
        return delivery == Delivery.SENT && own && id > 0 && id <= readThrough;
    }

    boolean canPlay() {
        return playable && id > 0;
    }
}
