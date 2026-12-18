package com.example.chatapp.chat;

import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;

final class ChatDirectoryQuery {
    enum Source { CONVERSATIONS, USERS, MESSAGES }

    final String keyword;
    private final EnumMap<Source, String> cursors = new EnumMap<>(Source.class);
    private final LinkedHashMap<String, ConversationRow> rows = new LinkedHashMap<>();
    private volatile boolean cancelled;

    ChatDirectoryQuery(String keyword) {
        this.keyword = keyword.strip();
    }

    void cancel() {
        cancelled = true;
    }

    boolean cancelled() {
        return cancelled;
    }

    List<ConversationRow> snapshot() {
        return List.copyOf(rows.values());
    }

    boolean containsConversation(long id) {
        return rows.containsKey(ConversationRow.key(Source.CONVERSATIONS, id, 0));
    }

    void updateConversation(long id, ConversationRow detail) {
        if (cancelled) return;
        String key = ConversationRow.key(Source.CONVERSATIONS, id, 0);
        if (detail == null) {
            rows.remove(key);
        } else if (key.equals(detail.key)) {
            rows.replace(key, detail);
        }
    }

    void apply(Source source, boolean firstPage, List<ConversationRow> page, String next) {
        if (cancelled) return;
        if (firstPage) rows.values().removeIf(row -> row.source == source);
        for (ConversationRow row : page) rows.put(row.key, row);
        advance(source, next, firstPage);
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
