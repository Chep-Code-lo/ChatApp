package com.example.chatapp.media;

import static org.junit.Assert.*;

import com.example.chatapp.media.MediaGalleryState.Item;
import com.example.chatapp.media.MediaGalleryState.Kind;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.time.Instant;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.ForwardingSource;
import okio.Okio;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class MediaFileSourceTest {
    @Rule public final TemporaryFolder folder = new TemporaryFolder();
    private static final URI ORIGIN = URI.create("https://media.invalid");
    private final Item image = new Item("7", "42", Kind.IMAGE, "photo.png", 4, null,
            Instant.EPOCH, "image/png", true);
    private Request seen;
    private boolean active = true;
    private int status = 200;
    private String range, type = "image/png";
    private byte[] bytes = {1, 2, 3, 4};
    private Runnable duringRead = () -> {};

    // The application interceptor always returns in-memory bytes, without calling proceed().
    private final OkHttpClient client = new OkHttpClient.Builder().followRedirects(false)
            .dns(host -> { throw new AssertionError("Unexpected DNS lookup"); })
            .addInterceptor(chain -> {
                seen = chain.request();
                var source = Okio.buffer(new ForwardingSource(new Buffer().write(bytes)) {
                    @Override public long read(Buffer sink, long count) throws IOException {
                        duringRead.run();
                        return super.read(sink, count);
                    }
                });
                var response = new Response.Builder().request(seen).protocol(Protocol.HTTP_1_1)
                        .code(status).message("local").body(ResponseBody.create(source, MediaType.get(type), 4));
                if (range != null) response.header("Content-Range", range);
                return response.build();
            }).build();
    private final MediaFileSource files = new MediaFileSource(5, ORIGIN, client,
            path -> new Request.Builder().url(ORIGIN + "/api/v1" + path)
                    .header("Authorization", "Bearer test-only"), () -> active);

    @Test public void fullRangeContentAndJpegThumbnailUseTheSession() throws IOException {
        for (boolean thumb : new boolean[]{false, true}) {
            status = thumb ? 200 : 206;
            type = thumb ? "image/jpeg" : "image/png";
            range = thumb ? null : "bytes 0-3/4";
            var file = files.new Download().fetch(folder.getRoot(), image, thumb);
            assertArrayEquals(bytes, Files.readAllBytes(file.toPath()));
            assertEquals("GET", seen.method());
            assertEquals(ORIGIN + "/api/v1/files/42/" + (thumb ? "thumbnail" : "content"), seen.url().toString());
            assertEquals("Bearer test-only", seen.header("Authorization"));
            assertEquals(thumb ? null : "bytes=0-", seen.header("Range"));
            assertEquals(thumb ? "image/jpeg" : "*/*", seen.header("Accept"));
            assertEquals("identity", seen.header("Accept-Encoding"));
            assertTrue(seen.cacheControl().noStore());
            Files.delete(file.toPath());
        }
    }

    @Test public void preservesHttpErrorsAndDoesNotSaveErrorBodies() {
        for (int code : new int[]{401, 403, 404, 416}) {
            status = code;
            var failure = assertThrows(MediaFileSource.HttpFailure.class,
                    () -> files.new Download().fetch(folder.getRoot(), image, false));
            assertEquals(code, failure.status);
        }
        assertEquals(0, folder.getRoot().list().length);
    }

    @Test public void rejectsWrongMimePartialRangesAndTruncatedFiles() {
        assertThrows(IOException.class, () -> files.new Download().fetch(folder.getRoot(), image, true));
        status = 206;
        range = "bytes 1-4/5";
        assertThrows(IOException.class, () -> files.new Download().fetch(folder.getRoot(), image, false));
        range = "bytes 0-3/4";
        bytes = new byte[2];
        assertThrows(IOException.class, () -> files.new Download().fetch(folder.getRoot(), image, false));
        assertEquals(0, folder.getRoot().list().length);
    }

    @Test public void cancelBeforeFetchAndLogoutDuringReadLeaveNoFile() {
        var download = files.new Download();
        download.cancel();
        assertThrows(InterruptedIOException.class, () -> download.fetch(folder.getRoot(), image, false));
        assertNull(seen);
        assertTrue(files.active(5));
        assertFalse(files.active(6));
        duringRead = () -> active = false;
        assertThrows(InterruptedIOException.class, () -> files.new Download().fetch(folder.getRoot(), image, false));
        assertFalse(files.active(5));
        assertEquals(0, folder.getRoot().list().length);
    }

    @Test public void rejectsWrongOriginWrongRouteAndMissingAuthorizationBeforeTransport() {
        for (String base : new String[]{"https://other.invalid/api/v1", ORIGIN + "/direct-chat", ORIGIN + "/api/v1"}) {
            var invalid = new MediaFileSource(5, ORIGIN, client, path -> {
                Request.Builder request = new Request.Builder().url(base + path);
                if (!base.equals(ORIGIN + "/api/v1")) request.header("Authorization", "Bearer test-only");
                return request;
            }, () -> true);
            assertThrows(IOException.class, () -> invalid.new Download().fetch(folder.getRoot(), image, false));
        }
        assertNull(seen);
    }

    @Test public void unavailableThumbnailsAndMismatchedKindsDoNotStartRequests() {
        Item unavailable = new Item("7", "42", Kind.VIDEO, "clip.mp4", 4, null,
                Instant.EPOCH, "video/mp4", false);
        Item mismatch = new Item("7", "42", Kind.IMAGE, "image.jpg", 4, null,
                Instant.EPOCH, "text/html", false);
        assertThrows(IOException.class, () -> files.new Download().fetch(folder.getRoot(), unavailable, true));
        assertThrows(IOException.class, () -> files.new Download().fetch(folder.getRoot(), mismatch, false));
        assertNull(seen);
    }

    @Test public void rejectsEmptyBearerAndRedirectFollowingClients() {
        var invalid = new MediaFileSource(5, ORIGIN, client, path -> new Request.Builder()
                .url(ORIGIN + "/api/v1" + path).header("Authorization", "Bearer "), () -> true);
        assertThrows(IOException.class, () -> invalid.new Download().fetch(folder.getRoot(), image, false));
        assertThrows(IllegalArgumentException.class, () -> new MediaFileSource(5, ORIGIN,
                client.newBuilder().followRedirects(true).build(), path -> new Request.Builder(), () -> true));
        assertNull(seen);
    }
}
