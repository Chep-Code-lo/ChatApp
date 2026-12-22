package com.example.chatapp.media;

import com.example.chatapp.media.MediaGalleryState.Item;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Uses the host's existing client and authenticated request builder, never a saved token. */
public final class MediaFileSource {
    private static final int MAX_GALLERY_BYTES = 256 * 1024;
    static final Set<String> DOCUMENTS = Set.of("application/pdf", "text/plain", "application/zip",
            "application/msword", "application/vnd.ms-excel", "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation");

    public interface AuthenticatedRequest {
        Request.Builder forPath(String path) throws IOException;
    }

    private final long accountId;
    private final URI origin;
    private final OkHttpClient client;
    private final OkHttpClient uploadClient;
    private final AuthenticatedRequest requests;
    private final BooleanSupplier sessionActive;

    public MediaFileSource(long accountId, URI origin, OkHttpClient client,
                           AuthenticatedRequest requests, BooleanSupplier sessionActive) {
        if (accountId <= 0 || !"https".equalsIgnoreCase(origin.getScheme()) || origin.getHost() == null
                || origin.getUserInfo() != null || origin.getQuery() != null || origin.getFragment() != null
                || client.followRedirects()) {
            throw new IllegalArgumentException("Expected an authenticated HTTPS session without redirects");
        }
        this.accountId = accountId;
        this.origin = origin;
        this.client = client;
        // Share the session's connection pool. Never automatically replay a non-idempotent POST.
        this.uploadClient = client.newBuilder()
                .retryOnConnectionFailure(false)
                .callTimeout(3, TimeUnit.MINUTES)
                .writeTimeout(30, TimeUnit.SECONDS)
                .build();
        this.requests = Objects.requireNonNull(requests);
        this.sessionActive = Objects.requireNonNull(sessionActive);
    }

    boolean active(long account) {
        return account == accountId && active();
    }

    boolean active() {
        return sessionActive.getAsBoolean();
    }

    static boolean supported(MediaGalleryState.Kind kind, String mime) {
        if (kind == null || mime == null) return false;
        switch (kind) {
            case IMAGE: return mime.equals("image/jpeg") || mime.equals("image/png") || mime.equals("image/webp");
            case VIDEO: return mime.equals("video/mp4");
            case VOICE: return mime.equals("audio/mp4") || mime.equals("audio/ogg");
            case FILE: return DOCUMENTS.contains(mime);
            default: return false;
        }
    }

    private Request checked(String path, Request.Builder request) throws IOException {
        Request built = request.header("Cache-Control", "no-cache, no-store").build();
        String authorization = built.header("Authorization");
        if (!active() || !origin.resolve("/api/v1" + path).equals(built.url().uri())
                || authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)
                || authorization.substring(7).isBlank()) {
            throw new IOException("Invalid authenticated media request");
        }
        return built;
    }

    Call uploadCall(RequestBody body) throws IOException {
        if (!active()) throw new InterruptedIOException();
        return uploadClient.newCall(checked("/files", requests.forPath("/files")
                .header("Accept", "application/json").post(body)));
    }

    Call galleryCall(MediaGalleryState.Request page) throws IOException {
        if (!active()) throw new InterruptedIOException();
        return client.newCall(checked(page.path, requests.forPath(page.path)
                .header("Accept", "application/json").get()));
    }

    static JSONObject readGalleryPage(Response response) throws IOException {
        try (ResponseBody body = response.body()) {
            if (response.code() != 200) throw new HttpFailure(response.code());
            if (body == null || body.contentType() == null || !"application".equals(body.contentType().type())
                    || !"json".equals(body.contentType().subtype()) || body.contentLength() > MAX_GALLERY_BYTES
                    || body.source().request(MAX_GALLERY_BYTES + 1L)) {
                throw new IOException("Invalid attachment page body");
            }
            JSONTokener json = new JSONTokener(body.string());
            Object value = json.nextValue();
            if (value instanceof JSONObject && json.nextClean() == 0) return (JSONObject) value;
        } catch (JSONException malformed) {
            // Parser messages can contain private attachment metadata.
        }
        throw new IOException("Invalid attachment page JSON");
    }

    static final class HttpFailure extends IOException {
        final int status;
        final String code;
        HttpFailure(int status) { this(status, ""); }
        HttpFailure(int status, String code) {
            super("Media HTTP " + status);
            this.status = status;
            this.code = code;
        }
    }

    /** One instance per transfer. The caller owns the returned private file. */
    final class Download {
        private volatile boolean stopped;
        private volatile Call call;

        void cancel() {
            stopped = true;
            Call running = call;
            if (running != null) running.cancel();
        }

        boolean cancelled() {
            return stopped || !sessionActive.getAsBoolean() || Thread.currentThread().isInterrupted();
        }

        File fetch(File directory, Item item, boolean thumbnail) throws IOException {
            if (cancelled()) throw new InterruptedIOException();
            long max = MediaTransfer.limit(item.kind, thumbnail);
            if (!supported(item.kind, item.mimeType)
                    || (thumbnail ? !item.thumbnailAvailable : item.sizeBytes <= 0 || item.sizeBytes > max)) {
                throw new IOException("Unavailable media");
            }
            String path = "/files/" + item.fileId + (thumbnail ? "/thumbnail" : "/content");
            Request.Builder request = requests.forPath(path).get()
                    .header("Accept", thumbnail ? "image/jpeg" : "*/*")
                    .header("Accept-Encoding", "identity");
            if (!thumbnail) request.header("Range", "bytes=0-");
            call = client.newCall(checked(path, request));
            if (cancelled()) {
                call.cancel();
                throw new InterruptedIOException();
            }
            File temporary = null;
            boolean complete = false;
            try {
                try (Response response = call.execute()) {
                    int status = response.code();
                    if (status != 200 && status != 206) throw new HttpFailure(status);
                    ResponseBody body = response.body();
                    String expectedType = thumbnail ? "image/jpeg" : item.mimeType;
                    if (body == null || body.contentType() == null || expectedType.isEmpty()
                            || !expectedType.equalsIgnoreCase(body.contentType().type() + "/" + body.contentType().subtype())) {
                        throw new IOException("Unexpected media type");
                    }
                    long length = MediaTransfer.validate(status, response.header("Content-Range"),
                            body.contentLength(), thumbnail ? -1 : item.sizeBytes, max);
                    temporary = File.createTempFile("media-" + accountId + "-", ".tmp", directory);
                    try (FileOutputStream output = new FileOutputStream(temporary)) {
                        MediaTransfer.copy(body.byteStream(), output, length, max, this::cancelled);
                    }
                }
                if (cancelled()) throw new InterruptedIOException();
                complete = true;
                return temporary;
            } finally {
                call = null;
                if (!complete && temporary != null) temporary.delete();
            }
        }
    }
}
