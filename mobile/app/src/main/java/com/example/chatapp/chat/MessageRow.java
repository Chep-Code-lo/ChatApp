package com.example.chatapp.chat;

final class MessageRow {
    final long id;
    final boolean own;
    final String sender;
    final String body;
    final String time;
    final boolean playable;
    final String fileId;

    MessageRow(long id, boolean own, String sender, String body, String time, boolean playable) {
        this(id, own, sender, body, time, playable, null);
    }

    MessageRow(long id, boolean own, String sender, String body, String time, boolean playable, String fileId) {
        this.fileId = fileId;
        this.id = id;
        this.own = own;
        this.sender = sender;
        this.body = body;
        this.time = time;
        this.playable = playable;
    }

    boolean sameContent(MessageRow other) {
        return own == other.own && playable == other.playable && sender.equals(other.sender)
                && body.equals(other.body) && time.equals(other.time)
                && java.util.Objects.equals(fileId, other.fileId);
    }

    boolean isRead(long readThrough) {
        return own && id <= readThrough;
    }

    boolean canPlay() {
        return playable && id > 0;
    }
}
