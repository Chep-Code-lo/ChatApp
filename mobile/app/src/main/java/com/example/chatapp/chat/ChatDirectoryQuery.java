package com.example.chatapp.chat;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import okhttp3.Call;

final class ChatDirectoryQuery {
    enum Source { CONVERSATIONS, USERS, MESSAGES }

    final String keyword;
    private final EnumMap<Source, String> cursors = new EnumMap<>(Source.class);
    private final EnumMap<Source, Set<String>> seen = new EnumMap<>(Source.class);
    private final LinkedHashMap<String, ConversationRow> rows = new LinkedHashMap<>();
    // Keep the server's page boundary, never infer a cursor from a conversation ID.
    private final HashMap<Long, String> pageStarts = new HashMap<>();
    private volatile boolean cancelled;
    private Call currentCall;

    ChatDirectoryQuery(String keyword) {
        this.keyword = keyword.strip();
    }

    synchronized void cancel() {
        cancelled = true;
        if (currentCall != null) currentCall.cancel();
        currentCall = null;
    }

    // One serial worker per screen. A keyword change may race with newCall().
    synchronized void register(Call call) {
        if (cancelled && call != null) call.cancel();
        else currentCall = call;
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

    String pageStart(long id) {
        return pageStarts.get(id);
    }

    void updateConversation(long id, ConversationRow detail) {
        if (cancelled) return;
        String key = ConversationRow.key(Source.CONVERSATIONS, id, 0);
        if (detail == null) {
            rows.remove(key);
            pageStarts.remove(id);
        } else if (key.equals(detail.key)) {
            rows.replace(key, detail);
        }
    }

    void apply(Source source, boolean firstPage, List<ConversationRow> page, String next) {
        if (cancelled) return;
        if (source == Source.CONVERSATIONS) {
            if (firstPage) pageStarts.clear();
            String start = cursor(source, firstPage);
            for (ConversationRow row : page) pageStarts.put(row.id, start);
        }
        if (firstPage) rows.values().removeIf(row -> row.source == source);
        for (ConversationRow row : page) rows.put(row.key, row);
        advance(source, next, firstPage);
    }

    // An account-specific event may update a loaded row, but only the REST
    // keyword query can decide if a renamed or newly joined group matches.
    boolean applySummary(ConversationRow summary) {
        if (cancelled || summary.source != Source.CONVERSATIONS) return false;
        ConversationRow prior = rows.get(summary.key);
        if (prior == null || prior.type != summary.type || prior.sameContent(summary)
                || (!keyword.isEmpty() && !prior.title.equals(summary.title))) return false;
        rows.put(summary.key, summary);
        return true;
    }

    // An isolated page does not establish that absent conversations disappeared.
    void refreshWindow(List<ConversationRow> page) {
        for (ConversationRow row : page) {
            if (row.source == Source.CONVERSATIONS) updateConversation(row.id, row);
        }
    }

    void refreshComplete(List<ConversationRow> page) {
        if (cancelled) return;
        // Keep people and message results at their positions while replacing
        // counts and dropping conversations that are no longer accessible.
        pageStarts.clear();
        for (ConversationRow row : page) {
            pageStarts.put(row.id, null);
            rows.put(row.key, row);
        }
        rows.values().removeIf(row -> row.source == Source.CONVERSATIONS && !pageStarts.containsKey(row.id));
        cursors.remove(Source.CONVERSATIONS);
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
        Set<String> visited = seen.computeIfAbsent(source, key -> new HashSet<>());
        if (firstPage) visited.clear();
        if (next == null || next.isBlank() || !visited.add(next)) {
            cursors.remove(source);
        } else {
            cursors.put(source, next);
        }
    }
}
