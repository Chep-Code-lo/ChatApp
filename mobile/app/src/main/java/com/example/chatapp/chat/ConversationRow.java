package com.example.chatapp.chat;

import com.example.chatapp.chat.ChatDirectoryQuery.Source;

final class ConversationRow {
    final Source source;
    final long id;
    final long anchor;
    final String key;
    final String title;
    final String preview;
    final String time;
    final long unread;

    ConversationRow(Source source, long id, long anchor, String title, String preview,
                    String time, long unread) {
        this.source = source;
        this.id = id;
        this.anchor = anchor;
        this.key = source.name() + ":" + id + ":" + anchor;
        this.title = title;
        this.preview = preview;
        this.time = time;
        this.unread = source == Source.CONVERSATIONS ? Math.max(0, unread) : 0;
    }

    boolean sameContent(ConversationRow other) {
        return unread == other.unread && title.equals(other.title)
                && preview.equals(other.preview) && time.equals(other.time);
    }

    String badge() {
        return unread == 0 ? "" : unread > 99 ? "99+" : Long.toString(unread);
    }
}
