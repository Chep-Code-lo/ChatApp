package com.example.chatapp.chat;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.StringJoiner;
import java.util.TreeMap;
import org.json.JSONObject;

/** Main-thread snapshots for a single conversation. Counts are absolute, never deltas. */
final class ChatReactionState {
    private final Map<Long, Snapshot> summaries = new HashMap<>();
    private long version;

    private static final class Snapshot {
        final String label;
        final long version;

        Snapshot(String label, long version) {
            this.label = label;
            this.version = version;
        }
    }

    // Stamp a REST read when it starts, or a socket event when it arrives.
    long nextVersion() {
        return ++version;
    }

    String label(long id) {
        Snapshot current = summaries.get(id);
        return current == null ? "" : current.label;
    }

    // A delayed send receipt or a replayed message.created can predate an update, including removal.
    void seed(JSONObject message) {
        long id = ChatData.id(message, "messageId");
        if (id <= 0 || summaries.containsKey(id)) return;
        String label = format(message.optJSONObject("reactionSummary"));
        if (label != null) summaries.put(id, new Snapshot(label, 0));
    }

    boolean update(JSONObject message, long requestedAt) {
        long id = ChatData.id(message, "messageId");
        Snapshot current = summaries.get(id);
        if (id <= 0 || current != null && current.version > requestedAt) return false;
        String label = format(message.optJSONObject("reactionSummary"));
        if (label == null) return false;
        summaries.put(id, new Snapshot(label, requestedAt));
        return !label.equals(current == null ? "" : current.label);
    }

    private static String format(JSONObject counts) {
        if (counts == null) return null;
        Map<String, Long> sorted = new TreeMap<>();
        for (Iterator<String> keys = counts.keys(); keys.hasNext();) {
            String emoji = keys.next();
            Object value = counts.opt(emoji);
            if (emoji.isBlank() || emoji.length() > 64 || !(value instanceof Integer || value instanceof Long)) {
                return null;
            }
            long count = ((Number) value).longValue();
            if (count <= 0) return null;
            sorted.put(emoji, count);
        }
        StringJoiner result = new StringJoiner("   ");
        sorted.forEach((emoji, count) -> result.add(emoji + " " + count));
        return result.toString();
    }
}
