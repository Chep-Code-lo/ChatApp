package com.example.chatapp.chat;

import com.example.chatapp.chat.ChatDirectoryQuery.Source;

final class ConversationRow {
    enum Type { DIRECT, GROUP }

    final Source source;
    final Type type;
    final long id;
    final long anchor;
    final String key;
    final String title;
    final String preview;
    final String time;
    final long unread;
    final long avatarId;
    // A message result shows its sender, even when it belongs to a group.
    final long profileUserId;

    ConversationRow(Source source, Type type, long id, long anchor, String title, String preview,
                    String time, long unread) {
        this(source, type, id, anchor, title, preview, time, unread, 0);
    }

    ConversationRow(Source source, Type type, long id, long anchor, String title, String preview,
                    String time, long unread, long avatarId) {
        this(source, type, id, anchor, title, preview, time, unread, avatarId, 0);
    }

    ConversationRow(Source source, Type type, long id, long anchor, String title, String preview,
                    String time, long unread, long avatarId, long senderId) {
        this.profileUserId = source == Source.USERS ? id : source == Source.MESSAGES ? senderId : 0;
        this.avatarId = avatarId;
        this.source = source;
        this.type = type;
        this.id = id;
        this.anchor = anchor;
        this.key = key(source, id, anchor);
        this.title = title;
        this.preview = preview;
        this.time = time;
        this.unread = source == Source.CONVERSATIONS ? Math.max(0, unread) : 0;
    }

    static String key(Source source, long id, long anchor) {
        return source.name() + ":" + id + ":" + anchor;
    }

    boolean sameContent(ConversationRow other) {
        return profileUserId == other.profileUserId && avatarId == other.avatarId && type == other.type
                && unread == other.unread && title.equals(other.title)
                && preview.equals(other.preview) && time.equals(other.time);
    }

    String badge() {
        return badge(unread);
    }

    static String badge(long unread) {
        return unread == 0 ? "" : unread > 99 ? "99+" : Long.toString(unread);
    }
}
