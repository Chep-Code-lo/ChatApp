package com.example.chatapp.media;

import com.example.chatapp.media.MediaGalleryState.Item;
import com.example.chatapp.media.MediaGalleryState.Kind;
import java.time.DateTimeException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class MediaGalleryPage {
    private MediaGalleryPage() {}

    static void apply(MediaGalleryState gallery, MediaGalleryState.Request request, JSONObject page) {
        if (!gallery.current(request)) return;
        try {
            decode(gallery, request, page);
        } catch (JSONException | IllegalArgumentException | DateTimeException invalid) {
            gallery.fail(request);
        }
    }

    private static void decode(MediaGalleryState gallery, MediaGalleryState.Request request, JSONObject page)
            throws JSONException {
        if (page == null) throw new JSONException("Missing attachment page");
        JSONArray records = page.getJSONArray("items");
        List<Item> items = new ArrayList<>();
        for (int i = 0; i < records.length(); i++) {
            JSONObject record = records.getJSONObject(i);
            JSONObject file = record.getJSONObject("attachment");
            Kind kind = Kind.valueOf(text(file, "kind"));
            Long duration = (kind == Kind.VOICE || kind == Kind.VIDEO) && !file.isNull("durationMs")
                    ? number(file, "durationMs") : null;
            items.add(new Item(text(record, "messageId"), text(file, "fileId"), kind,
                    text(file, "originalName"), number(file, "sizeBytes"), duration,
                    Instant.parse(text(record, "createdAt")), text(file, "mimeType"),
                    Boolean.TRUE.equals(file.opt("thumbnailAvailable"))));
        }
        String cursor = page.isNull("nextCursor") ? null : text(page, "nextCursor");
        gallery.complete(request, items, cursor, page.getBoolean("hasMore"));
    }

    private static String text(JSONObject object, String key) throws JSONException {
        Object value = object.get(key);
        if (value instanceof String) return (String) value;
        throw new JSONException("Expected string for " + key);
    }

    private static long number(JSONObject object, String key) throws JSONException {
        Object value = object.get(key);
        if (value instanceof Long || value instanceof Integer) return ((Number) value).longValue();
        throw new JSONException("Expected integer for " + key);
    }
}
