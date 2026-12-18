package com.example.chatapp.media;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.example.chatapp.media.MediaGalleryState.Kind;
import java.time.Instant;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

/** Exercises the platform's org.json implementation without making any network requests. */
public class MediaGalleryPageTest {
    private final MediaGalleryState gallery = new MediaGalleryState(12, Kind.VOICE);

    private static JSONObject record() throws JSONException {
        JSONObject file = new JSONObject().put("fileId", "9007199254740993").put("kind", "VOICE")
                .put("originalName", "voice.m4a").put("mimeType", "audio/mp4")
                .put("sizeBytes", 25400).put("durationMs", 3200).put("thumbnailAvailable", false);
        return new JSONObject().put("attachment", file).put("messageId", "72")
                .put("senderId", "35").put("createdAt", "2026-12-17T18:15:45.123Z");
    }

    private static JSONObject page(JSONObject item) throws JSONException {
        return new JSONObject().put("items", new JSONArray().put(item))
                .put("nextCursor", JSONObject.NULL).put("hasMore", false);
    }

    @Test public void decodesNestedAttachmentWithoutRoundingIdentifiers() throws JSONException {
        MediaGalleryPage.apply(gallery, gallery.begin(), page(record()));
        assertFalse(gallery.failed());
        assertEquals(1, gallery.count());
        var row = gallery.matching("voice").get(0);
        assertEquals("72", row.messageId);
        assertEquals("9007199254740993", row.fileId);
        assertEquals(25400L, row.sizeBytes);
        assertEquals(Long.valueOf(3200), row.durationMs);
        assertEquals("audio/mp4", row.mimeType);
        assertFalse(row.thumbnailAvailable);
        assertEquals(Instant.parse("2026-12-17T18:15:45.123Z"), row.createdAt);
    }

    @Test public void onlyAdvertisedImageAndVideoThumbnailsCanBeRequested() throws JSONException {
        for (Kind kind : Kind.values()) {
            gallery.reset(kind);
            JSONObject item = record();
            item.getJSONObject("attachment").put("kind", kind.name()).put("thumbnailAvailable", true);
            MediaGalleryPage.apply(gallery, gallery.begin(), page(item));
            assertEquals(kind == Kind.IMAGE || kind == Kind.VIDEO, gallery.matching("").get(0).thumbnailAvailable);
        }
    }

    @Test public void nullDurationDoesNotBecomeZero() throws JSONException {
        JSONObject item = record();
        item.getJSONObject("attachment").put("durationMs", JSONObject.NULL);
        MediaGalleryPage.apply(gallery, gallery.begin(), page(item));
        assertNull(gallery.matching("").get(0).durationMs);
    }

    @Test public void handlesEmptyFinalPage() throws JSONException {
        MediaGalleryPage.apply(gallery, gallery.begin(), page(record()).put("items", new JSONArray()));
        assertEquals(0, gallery.count());
        assertFalse(gallery.failed());
        assertNull(gallery.begin());
    }

    @Test public void malformedNextPageCannotExposePartialOrOldRows() throws JSONException {
        JSONObject initial = page(record()).put("hasMore", true).put("nextCursor", "abc");
        MediaGalleryPage.apply(gallery, gallery.begin(), initial);
        assertEquals(1, gallery.count());
        JSONObject next = page(record().put("messageId", "71"));
        next.getJSONArray("items").put(record().put("createdAt", "not-a-date"));
        MediaGalleryPage.apply(gallery, gallery.begin(), next);
        assertTrue(gallery.failed());
        assertEquals(0, gallery.count());
        assertFalse(gallery.begin().path.contains("cursor="));
    }

    @Test public void missingOrWrongFieldsNeverProduceFakeNames() throws JSONException {
        JSONObject noName = record();
        noName.getJSONObject("attachment").put("originalName", JSONObject.NULL);
        JSONObject wrongKind = record();
        wrongKind.getJSONObject("attachment").put("kind", "VIDEO");
        for (JSONObject response : new JSONObject[]{null, new JSONObject(), page(noName), page(wrongKind)}) {
            MediaGalleryPage.apply(gallery, gallery.begin(), response);
            assertTrue(gallery.failed());
            assertEquals(0, gallery.count());
        }
    }
}
