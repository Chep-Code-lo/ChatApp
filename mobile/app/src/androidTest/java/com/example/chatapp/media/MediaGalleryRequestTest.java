package com.example.chatapp.media;

import static org.junit.Assert.*;

import com.example.chatapp.media.MediaGalleryState.Item;
import com.example.chatapp.media.MediaGalleryState.Kind;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONObject;
import org.junit.Test;

/** Uses the Android JSON parser and a local interceptor that never forwards a request. */
public class MediaGalleryRequestTest {
    private static final URI ORIGIN = URI.create("https://media.invalid");
    private final MediaGalleryState gallery = new MediaGalleryState(42, Kind.FILE);
    private boolean active = true;
    private int status = 200;
    private String type = "application/json; charset=utf-8";
    private String body = "{\"items\":[],\"hasMore\":false,\"nextCursor\":null}";
    private Request seen;
    private final OkHttpClient client = new OkHttpClient.Builder().followRedirects(false)
            .dns(host -> { throw new AssertionError("Unexpected DNS lookup"); })
            .addInterceptor(chain -> {
                seen = chain.request();
                return new Response.Builder().request(seen).protocol(Protocol.HTTP_1_1)
                        .code(status).message("local")
                        .body(ResponseBody.create(new Buffer().writeUtf8(body), MediaType.get(type), -1L))
                        .build();
            }).build();
    private final MediaFileSource files = new MediaFileSource(5, ORIGIN, client,
            path -> new Request.Builder().url(ORIGIN + "/api/v1" + path)
                    .header("Authorization", "Bearer test-only"), () -> active);

    private JSONObject read(MediaGalleryState.Request page) throws IOException {
        try (Response response = files.galleryCall(page).execute()) {
            return MediaFileSource.readGalleryPage(response);
        }
    }

    @Test public void sharedGetPreservesCursorAndReturnsObjectForPageDecoder() throws IOException {
        Item item = new Item("8", "7", Kind.FILE, "item.txt", 10, null, Instant.EPOCH);
        gallery.complete(gallery.begin(), List.of(item), "a+/b=&%", true);
        var page = gallery.begin();
        MediaGalleryPage.apply(gallery, page, read(page));
        assertEquals("GET", seen.method());
        assertEquals(ORIGIN + "/api/v1/conversations/42/attachments?type=FILE&limit=20&cursor=a%2B%2Fb%3D%26%25",
                seen.url().toString());
        assertEquals("application/json", seen.header("Accept"));
        assertTrue(seen.header("Authorization").startsWith("Bearer "));
        assertTrue(seen.cacheControl().noStore());
        assertFalse(gallery.failed());
        assertFalse(gallery.hasMore());
        assertEquals(1, gallery.count());
    }

    @Test public void inactiveSessionOrWrongApiPathCannotReachTransport() {
        var page = gallery.begin();
        MediaFileSource wrong = new MediaFileSource(5, ORIGIN, client, path ->
                new Request.Builder().url(ORIGIN + "/api/v1/direct-chat" + path)
                        .header("Authorization", "Bearer test-only"), () -> true);
        assertThrows(IOException.class, () -> wrong.galleryCall(page));
        active = false;
        assertThrows(InterruptedIOException.class, () -> files.galleryCall(page));
        assertNull(seen);
    }

    @Test public void httpFailureIsPreservedWithoutDecodingTheBody() {
        var page = gallery.begin();
        body = "not a page";
        for (int code : new int[]{204, 301, 401, 403, 404, 429, 503}) {
            status = code;
            assertEquals(code, assertThrows(MediaFileSource.HttpFailure.class, () -> read(page)).status);
        }
    }

    @Test public void rejectsWrongMimeBrokenJsonAndOversizedUnknownLength() {
        var page = gallery.begin();
        type = "text/html";
        assertThrows(IOException.class, () -> read(page));
        type = "application/json";
        for (String invalid : new String[]{"", "[]", "{", "{}{}", body + " ".repeat(256 * 1024)}) {
            body = invalid;
            assertThrows(IOException.class, () -> read(page));
        }
    }
}
