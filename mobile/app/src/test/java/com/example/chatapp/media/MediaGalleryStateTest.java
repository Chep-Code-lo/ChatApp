package com.example.chatapp.media;

import static org.junit.Assert.*;

import com.example.chatapp.media.MediaGalleryState.Item;
import com.example.chatapp.media.MediaGalleryState.Kind;
import com.example.chatapp.media.MediaGalleryState.Request;
import java.time.Instant;
import java.util.List;
import org.junit.Test;

public class MediaGalleryStateTest {
    private final MediaGalleryState gallery = new MediaGalleryState(42, Kind.FILE);
    private final Item first = file("9", "12", "Báo cáo.pdf");
    private static final String START = "/conversations/42/attachments?type=FILE&limit=20";

    private static Item file(String message, String id, String name) {
        return new Item(message, id, Kind.FILE, name, 1024, null, Instant.EPOCH);
    }

    @Test public void usesSharedPathAndEncodesOpaqueCursorOnlyOnce() {
        Request page = gallery.begin();
        assertEquals(START, page.path);
        assertTrue(gallery.loading());
        assertNull(gallery.begin());
        gallery.complete(page, List.of(first), "a+/b=&%", true);
        Request next = gallery.begin();
        assertEquals(START + "&cursor=a%2B%2Fb%3D%26%25", next.path);
        gallery.complete(next, List.of(), null, false);
        assertFalse(gallery.loading());
        assertFalse(gallery.hasMore());
        assertNull(gallery.begin());
    }

    @Test public void resetsOnKindChangeAndIgnoresStaleSuccessAndFailure() {
        gallery.complete(gallery.begin(), List.of(first), "p2", true);
        Request previous = gallery.begin();
        gallery.reset(Kind.IMAGE);
        Request current = gallery.begin();
        assertEquals("/conversations/42/attachments?type=IMAGE&limit=20", current.path);
        gallery.complete(previous, List.of(first), null, false);
        gallery.fail(previous);
        assertTrue(gallery.current(current));
        assertFalse(gallery.failed());
        assertEquals(0, gallery.count());
        Item image = new Item("10", "3", Kind.IMAGE, "a.jpg", 40, null, Instant.EPOCH);
        gallery.complete(current, List.of(image), null, false);
        assertEquals(List.of(image), gallery.matching(""));
    }

    @Test public void removesOnlyDuplicatePairsAndPreservesServerOrderWhenFiltering() {
        Item sameMessage = file("9", "15", "Đề án.txt");
        Item forwarded = file("8", "12", first.name);
        gallery.complete(gallery.begin(), List.of(first, sameMessage), "next", true);
        gallery.complete(gallery.begin(), List.of(file("9", "12", first.name), forwarded), null, false);
        assertEquals(List.of(first, sameMessage, forwarded), gallery.matching("  "));
        assertEquals(List.of(first, forwarded), gallery.matching("  BÁO CÁO  "));
        assertTrue(gallery.matching("missing").isEmpty());
        assertEquals(3, gallery.count());
    }

    @Test public void failureClearsPrivateRowsAndRetryStartsAtFirstPage() {
        gallery.complete(gallery.begin(), List.of(first), "next", true);
        Request page = gallery.begin();
        gallery.fail(page);
        assertTrue(gallery.failed());
        assertFalse(gallery.hasMore());
        assertTrue(gallery.matching("").isEmpty());
        Request retry = gallery.begin();
        assertEquals(START, retry.path);
        gallery.complete(page, List.of(first), null, false);
        assertTrue(gallery.current(retry));
        assertFalse(gallery.failed());
        assertEquals(0, gallery.count());
    }

    @Test public void cursorCyclesAndInconsistentPagesFailClosed() {
        gallery.complete(gallery.begin(), List.of(first), "a", true);
        gallery.complete(gallery.begin(), List.of(file("8", "2", "b")), "b", true);
        gallery.complete(gallery.begin(), List.of(file("7", "3", "c")), "a", true);
        assertTrue(gallery.failed());
        assertEquals(0, gallery.count());
        for (String invalid : new String[]{null, " ", "x".repeat(129)}) {
            gallery.complete(gallery.begin(), List.of(first), invalid, true);
            assertTrue(gallery.failed());
        }
        gallery.complete(gallery.begin(), List.of(), "next", true);
        assertTrue(gallery.failed());
        gallery.complete(gallery.begin(), List.of(first), "next", false);
        assertTrue(gallery.failed());
    }

    @Test public void wrongKindCannotLeakIntoSelectedTab() {
        gallery.reset(Kind.VOICE);
        gallery.complete(gallery.begin(), List.of(first), null, false);
        assertTrue(gallery.failed());
        assertEquals(0, gallery.count());
    }

    @Test public void validatesDecimalIdsAndOmitsUnknownDuration() {
        assertThrows(IllegalArgumentException.class, () -> new MediaGalleryState(0, Kind.VOICE));
        for (String id : new String[]{"0", "-1", "+1", "01", "x", "9223372036854775808"}) {
            assertThrows(IllegalArgumentException.class, () -> file(id, "1", "a"));
            assertThrows(IllegalArgumentException.class, () -> file("1", id, "a"));
        }
        for (Long ms : new Long[]{null, 0L, -1L, 1234L}) {
            Item voice = new Item("9", "1", Kind.VOICE, "v.m4a", 20, ms, Instant.EPOCH);
            assertEquals(ms != null && ms > 0 ? ms : null, voice.durationMs);
        }
    }
}
