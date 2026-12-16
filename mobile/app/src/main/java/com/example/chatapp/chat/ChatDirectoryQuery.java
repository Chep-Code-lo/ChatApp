package com.example.chatapp.chat;

import java.util.EnumMap;

final class ChatDirectoryQuery {
    enum Source { CONVERSATIONS, USERS, MESSAGES }

    final String keyword;
    private final EnumMap<Source, String> cursors = new EnumMap<>(Source.class);
    private volatile boolean cancelled;

    ChatDirectoryQuery(String keyword) {
        this.keyword = keyword.strip();
    }

    void cancel() {
        cancelled = true;
    }

    boolean shouldFetch(Source source, boolean firstPage) {
        return !cancelled && (firstPage || cursors.containsKey(source))
                && (source == Source.CONVERSATIONS || !keyword.isEmpty());
    }

    boolean hasMore() {
        return !cancelled && !cursors.isEmpty();
    }

    String cursor(Source source, boolean firstPage) {
        return firstPage ? null : cursors.get(source);
    }

    void advance(Source source, String next, boolean firstPage) {
        if (next == null || (!firstPage && next.equals(cursors.get(source)))) {
            cursors.remove(source);
        } else {
            cursors.put(source, next);
        }
    }
}
