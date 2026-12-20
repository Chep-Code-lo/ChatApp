package com.example.chatapp.chat;

final class MessageRow {
    enum Delivery { PENDING, SENT, FAILED }

    final long id;
    final boolean own;
    final String sender;
    final String body;
    final String time;
    final String day;
    final boolean playable;
    final String fileId;
    final ChatAttachment attachment;
    final boolean textMessage;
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
        this(id, own, sender, body, time, playable, fileId, reply, null, !playable, null);
    }

    MessageRow(long id, boolean own, String sender, String body, String time, boolean playable, String fileId,
               ChatReply reply, ChatAttachment attachment, boolean textMessage, String forwardedBy) {
        this(id, own, sender, body, time, playable, fileId, reply, attachment, textMessage, forwardedBy, "");
    }

    MessageRow(long id, boolean own, String sender, String body, String time, boolean playable, String fileId,
               ChatReply reply, ChatAttachment attachment, boolean textMessage, String forwardedBy, String day) {
        this.day = day;
        this.textMessage = textMessage;
        this.forwardedBy = forwardedBy;
        this.attachment = attachment;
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

    MessageRow(ChatOutbox.Draft draft, String time) {
        this.day = MessageDisplay.day(draft.createdAt, java.time.ZoneId.systemDefault());
        this.textMessage = false;
        this.forwardedBy = null;
        this.draft = draft;
        this.attachment = draft.attachment;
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
        return attachment != null && body.isBlank() && attachment.originalName != null ? attachment.originalName : body;
    }

    boolean sameContent(MessageRow other) {
        return draft == other.draft && own == other.own && playable == other.playable && sender.equals(other.sender)
                && body.equals(other.body) && day.equals(other.day) && time.equals(other.time) && textMessage == other.textMessage
                && java.util.Objects.equals(forwardedBy, other.forwardedBy)
                && java.util.Objects.equals(reply, other.reply)
                && java.util.Objects.equals(attachment, other.attachment)
                && java.util.Objects.equals(fileId, other.fileId);
    }

    boolean isRead(long readThrough) {
        return delivery == Delivery.SENT && own && id > 0 && id <= readThrough;
    }

    boolean canPlay() {
        return playable && id > 0;
    }
}
