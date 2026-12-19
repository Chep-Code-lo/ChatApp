package com.example.chatapp.media;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** One conversation and one attachment kind per cursor chain. */
final class MediaGalleryState {
    enum Kind { FILE, IMAGE, VIDEO, VOICE }

    static final class Item {
        final String messageId, fileId, name, mimeType;
        final boolean thumbnailAvailable;
        final Kind kind;
        final long sizeBytes;
        final Long durationMs;
        final Instant createdAt;

        Item(String messageId, String fileId, Kind kind, String name, long sizeBytes,
             Long durationMs, Instant createdAt) {
            this(messageId, fileId, kind, name, sizeBytes, durationMs, createdAt, "", false);
        }

        Item(String messageId, String fileId, Kind kind, String name, long sizeBytes,
             Long durationMs, Instant createdAt, String mimeType, boolean thumbnailAvailable) {
            this.messageId = requireId(messageId);
            this.fileId = requireId(fileId);
            this.kind = Objects.requireNonNull(kind);
            if (name == null || name.isBlank() || sizeBytes < 0) {
                throw new IllegalArgumentException("Invalid attachment metadata");
            }
            this.name = name;
            this.sizeBytes = sizeBytes;
            this.durationMs = durationMs != null && durationMs > 0 ? durationMs : null;
            this.createdAt = Objects.requireNonNull(createdAt);
            this.mimeType = Objects.requireNonNull(mimeType).strip().toLowerCase(Locale.ROOT);
            this.thumbnailAvailable = thumbnailAvailable && (kind == Kind.IMAGE || kind == Kind.VIDEO);
        }

        private static String requireId(String value) {
            long id = Long.parseLong(value);
            if (id <= 0 || !Long.toString(id).equals(value)) {
                throw new IllegalArgumentException("Invalid attachment ID");
            }
            return value;
        }
    }

    static final class Request {
        final String path;

        private Request(long conversationId, Kind kind, String cursor) {
            path = "/conversations/" + conversationId + "/attachments?type=" + kind.name()
                    + "&limit=20" + (cursor == null ? "" : "&cursor="
                    + URLEncoder.encode(cursor, StandardCharsets.UTF_8));
        }
    }

    private final long conversationId;
    private final Map<String, Item> rows = new LinkedHashMap<>();
    private final Set<String> cursors = new HashSet<>();
    private Kind kind;
    private String next;
    private Request pending;
    private boolean loaded, failed;

    MediaGalleryState(long conversationId, Kind kind) {
        if (conversationId <= 0) throw new IllegalArgumentException("Invalid conversation ID");
        this.conversationId = conversationId;
        reset(kind);
    }

    void reset(Kind kind) {
        this.kind = Objects.requireNonNull(kind);
        pending = null;
        next = null;
        loaded = failed = false;
        rows.clear();
        cursors.clear();
    }

    Kind kind() { return kind; }
    int count() { return rows.size(); }
    boolean loading() { return pending != null; }
    boolean needsFirstPage() { return !loaded && !loading() && !failed; }
    boolean failed() { return failed; }
    boolean hasMore() { return next != null; }
    boolean current(Request request) { return request != null && pending == request; }

    Request begin() {
        if (loading() || (loaded && !hasMore())) return null;
        failed = false;
        pending = new Request(conversationId, kind, next);
        return pending;
    }

    void complete(Request request, List<Item> items, String cursor, boolean hasMore) {
        if (!current(request)) return;
        if (hasMore != (cursor != null) || (cursor != null && (cursor.isBlank()
                || cursor.length() > 128 || items.isEmpty() || cursors.contains(cursor)))) {
            fail(request);
            return;
        }
        for (Item item : items) {
            if (item.kind != kind) {
                fail(request);
                return;
            }
            // Forwarding the same file to this conversation creates a distinct message.
            rows.putIfAbsent(item.messageId + "/" + item.fileId, item);
        }
        if (cursor != null) cursors.add(cursor);
        next = cursor;
        loaded = true;
        pending = null;
    }

    void fail(Request request) {
        if (!current(request)) return;
        // The shared error callback does not distinguish a connection error from lost membership.
        reset(kind);
        failed = true;
    }

    List<Item> matching(String search) {
        String term = search.strip().toLowerCase(Locale.ROOT);
        List<Item> matches = new ArrayList<>();
        for (Item item : rows.values()) {
            if (term.isEmpty() || item.name.toLowerCase(Locale.ROOT).contains(term)) matches.add(item);
        }
        return matches;
    }
}
