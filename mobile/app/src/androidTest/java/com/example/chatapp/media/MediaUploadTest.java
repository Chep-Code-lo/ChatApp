package com.example.chatapp.media;

import static org.junit.Assert.*;

import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.media.MediaGalleryState.Kind;
import java.io.File;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** The interceptor consumes the real multipart body locally and never calls proceed(). */
public class MediaUploadTest {
    private static final URI ORIGIN = URI.create("https://media.invalid");
    private static final String ID = "9007199254740993";
    private static final String CONTENT = "upload\n".repeat(4096);
    private static final String RECEIPT = "{\"fileId\":\"" + ID + "\",\"kind\":\"FILE\","
            + "\"sizeBytes\":" + CONTENT.length() + ",\"mimeType\":\"text/plain\","
            + "\"originalName\":\"notes.txt\",\"thumbnailAvailable\":false}";
    private final Buffer wire = new Buffer();
    private final List<Integer> progress = new ArrayList<>();
    private File file;
    private Request seen;
    private int requests;
    private boolean active = true;
    private int status = 201;
    private String receipt = RECEIPT;
    private Runnable afterWrite = () -> {};
    private final OkHttpClient client = new OkHttpClient.Builder().followRedirects(false)
            .dns(host -> { throw new AssertionError("Unexpected DNS lookup"); })
            .addInterceptor(chain -> {
                requests++;
                seen = chain.request();
                seen.body().writeTo(wire);
                afterWrite.run();
                return new Response.Builder().request(seen).protocol(Protocol.HTTP_1_1)
                        .code(status).message("local")
                        .body(ResponseBody.create(receipt, MediaType.get("application/json"))).build();
            }).build();
    private final MediaFileSource source = new MediaFileSource(5, ORIGIN, client,
            path -> new Request.Builder().url(ORIGIN + "/api/v1" + path)
                    .header("Authorization", "Bearer test-only"), () -> active);

    @Before public void prepare() throws IOException {
        File cache = InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir();
        file = File.createTempFile("upload-", ".tmp", cache);
        Files.write(file.toPath(), CONTENT.getBytes(StandardCharsets.UTF_8));
    }

    @After public void cleanUp() throws IOException {
        if (file != null) Files.deleteIfExists(file.toPath());
    }

    private String execute(MediaUpload upload) throws IOException {
        return upload.execute(file, "notes.txt", "text/plain", Kind.FILE, progress::add);
    }

    @Test public void postsFileAndKindOnceAndOnlyConfirmsAfterReceipt() throws IOException {
        MediaUpload upload = new MediaUpload(source);
        afterWrite = () -> assertFalse(progress.contains(100));
        assertEquals(ID, execute(upload));
        assertEquals("POST", seen.method());
        assertEquals(ORIGIN + "/api/v1/files", seen.url().toString());
        assertEquals("Bearer test-only", seen.header("Authorization"));
        assertTrue(seen.body().isOneShot());
        assertTrue(seen.body().contentType().toString().startsWith("multipart/form-data; boundary="));
        assertEquals(seen.body().contentLength(), wire.size());
        String multipart = wire.readUtf8();
        assertTrue(multipart.contains("name=\"kind\""));
        assertTrue(multipart.contains("\r\n\r\nFILE\r\n"));
        assertTrue(multipart.contains("name=\"file\"; filename=\"notes.txt\""));
        assertTrue(multipart.contains("Content-Type: text/plain\r\n"));
        assertTrue(multipart.contains("\r\n\r\n" + CONTENT + "\r\n"));
        assertFalse(multipart.contains("name=\"durationMs\""));
        assertTrue(progress.size() > 2);
        assertEquals(Integer.valueOf(0), progress.get(0));
        assertEquals(Integer.valueOf(100), progress.get(progress.size() - 1));
        for (int i = 1; i < progress.size(); i++) assertTrue(progress.get(i - 1) < progress.get(i));
        assertThrows(IOException.class, () -> seen.body().writeTo(new Buffer()));
        assertThrows(IOException.class, () -> execute(upload));
        assertEquals(1, requests);
    }

    @Test public void usesSelectedImageAndVideoKindsAndMimeTypes() throws IOException {
        for (Kind kind : new Kind[]{Kind.IMAGE, Kind.VIDEO}) {
            String mime = kind == Kind.IMAGE ? "image/png" : "video/mp4";
            String name = kind == Kind.IMAGE ? "pic.png" : "clip.mp4";
            receipt = RECEIPT.replace("FILE", kind.name()).replace("text/plain", mime)
                    .replace("notes.txt", name);
            assertEquals(ID, new MediaUpload(source).execute(file, name, mime, kind, progress::add));
            String multipart = wire.readUtf8();
            assertTrue(multipart.contains("\r\n\r\n" + kind.name() + "\r\n"));
            assertTrue(multipart.contains("Content-Type: " + mime + "\r\n"));
        }
    }

    @Test public void refusesVoiceWrongMimeEmptyFileAndInactiveSessionBeforeTransport() throws IOException {
        assertThrows(IOException.class, () -> new MediaUpload(source)
                .execute(file, "msg.m4a", "audio/mp4", Kind.VOICE, progress::add));
        assertThrows(IOException.class, () -> new MediaUpload(source)
                .execute(file, "pic.png", "text/plain", Kind.IMAGE, progress::add));
        MediaUpload cancelled = new MediaUpload(source);
        cancelled.cancel();
        assertThrows(InterruptedIOException.class, () -> execute(cancelled));
        active = false;
        assertThrows(InterruptedIOException.class, () -> execute(new MediaUpload(source)));
        active = true;
        Files.write(file.toPath(), new byte[0]);
        assertThrows(IOException.class, () -> execute(new MediaUpload(source)));
        assertEquals(0, requests);
    }

    @Test public void onlyAllowsAuthenticatedSharedFilesPathOnSessionOrigin() {
        for (String url : new String[]{"https://elsewhere.invalid/api/v1/files",
                ORIGIN + "/api/v1/direct-chat/files", ORIGIN + "/api/v1/files?target=other"}) {
            MediaFileSource wrongUrl = new MediaFileSource(5, ORIGIN, client,
                    path -> new Request.Builder().url(url).header("Authorization", "Bearer test-only"), () -> true);
            assertThrows(IOException.class, () -> execute(new MediaUpload(wrongUrl)));
        }
        MediaFileSource missingAuth = new MediaFileSource(5, ORIGIN, client,
                path -> new Request.Builder().url(ORIGIN + "/api/v1" + path), () -> true);
        assertThrows(IOException.class, () -> execute(new MediaUpload(missingAuth)));
        assertFalse(source.active(6));
        assertEquals(0, requests);
    }

    @Test public void cancelDuringStreamingStopsBeforeEndOfFile() {
        MediaUpload upload = new MediaUpload(source);
        assertThrows(IOException.class, () -> upload.execute(file, "notes.txt", "text/plain", Kind.FILE,
                percent -> {
                    progress.add(percent);
                    if (percent > 0) upload.cancel();
                }));
        assertEquals(1, requests);
        assertTrue(wire.size() > 0 && wire.size() < file.length());
        assertFalse(progress.contains(100));
    }

    @Test public void discardsSuccessAfterSessionChange() {
        afterWrite = () -> active = false;
        assertThrows(InterruptedIOException.class, () -> execute(new MediaUpload(source)));
        assertEquals(1, requests);
        assertFalse(progress.contains(100));
    }

    @Test public void propagatesHttpStatusWithoutConfirmingOrRetrying() {
        for (int code : new int[]{200, 307, 401, 403, 413, 415, 429, 503}) {
            status = code;
            int before = requests;
            var failure = assertThrows(MediaFileSource.HttpFailure.class, () -> execute(new MediaUpload(source)));
            assertEquals(code, failure.status);
            assertEquals(before + 1, requests);
        }
        assertFalse(progress.contains(100));
    }

    @Test public void rejectsInvalidOrMismatchedReceipts() {
        for (String invalid : new String[]{
                "{}", RECEIPT.replace(ID, "0"), RECEIPT.replace(ID, "012"),
                RECEIPT.replace(ID, "9223372036854775808"), RECEIPT.replace("\"" + ID + "\"", ID),
                RECEIPT.replace("FILE", "VIDEO"), RECEIPT.replace("" + CONTENT.length(), "1"),
                RECEIPT.replace("" + CONTENT.length(), "\"" + CONTENT.length() + "\""),
                RECEIPT + " ".repeat(65536)}) {
            receipt = invalid;
            assertThrows(IOException.class, () -> execute(new MediaUpload(source)));
        }
        assertFalse(progress.contains(100));
    }
}
