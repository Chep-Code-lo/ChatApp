package com.example.chatapp.media;

import com.example.chatapp.media.MediaGalleryState.Kind;
import java.io.File;
import java.io.FileInputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.IntConsumer;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSink;
import org.json.JSONException;
import org.json.JSONObject;

/** One explicit upload attempt. Only a confirmed file ID may be handed to Chat. */
final class MediaUpload {
    private static final int MAX_RECEIPT_BYTES = 64 * 1024;
    private final MediaFileSource source;
    private final AtomicBoolean started = new AtomicBoolean();
    private volatile boolean stopped;
    private volatile Call call;

    MediaUpload(MediaFileSource source) {
        this.source = source;
    }

    void cancel() {
        stopped = true;
        Call running = call;
        if (running != null) running.cancel();
    }

    private boolean cancelled() {
        return stopped || Thread.currentThread().isInterrupted() || !source.active();
    }

    private void checkActive() throws InterruptedIOException {
        if (cancelled()) throw new InterruptedIOException("Upload cancelled");
    }

    String execute(File file, String name, String mime, Kind kind, IntConsumer progress) throws IOException {
        if (!started.compareAndSet(false, true)) throw new IOException("Upload already attempted");
        checkActive();
        if (kind == Kind.VOICE || !MediaFileSource.supported(kind, mime)
                || name == null || name.isBlank() || file == null || !file.isFile()) {
            throw new IOException("Unsupported attachment");
        }
        long size = file.length();
        if (size <= 0 || size > MediaTransfer.limit(kind, false)) throw new IOException("Invalid upload size");

        RequestBody body = new MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("kind", kind.name())
                .addFormDataPart("file", name, content(file, size, mime, progress))
                .build();
        progress.accept(0);
        checkActive();
        call = source.uploadCall(oneShot(body));
        try {
            checkActive();
            try (Response response = call.execute()) {
                checkActive();
                if (response.code() != 201) {
                    String code = "";
                    if (response.code() == 413) {
                        try {
                            var error = new JSONObject(response.peekBody(8192).string()).optJSONObject("error");
                            if (error != null) code = error.optString("code");
                        } catch (JSONException | IOException ignored) {
                            // A reverse proxy can also return a plain HTTP 413.
                        }
                    }
                    throw new MediaFileSource.HttpFailure(response.code(), code);
                }
                String id = fileId(response.body(), kind, size);
                checkActive();
                progress.accept(100);
                return id;
            }
        } finally {
            call = null;
        }
    }

    // OkHttp 4.12 checks the outer body before following up a POST.
    private static RequestBody oneShot(RequestBody body) {
        return new RequestBody() {
            private final AtomicBoolean written = new AtomicBoolean();

            @Override public boolean isOneShot() { return true; }
            @Override public MediaType contentType() { return body.contentType(); }
            @Override public long contentLength() throws IOException { return body.contentLength(); }
            @Override public void writeTo(BufferedSink sink) throws IOException {
                if (!written.compareAndSet(false, true)) throw new IOException("Upload replay refused");
                body.writeTo(sink);
            }
        };
    }

    private RequestBody content(File file, long size, String mime, IntConsumer progress) {
        return new RequestBody() {
            @Override public MediaType contentType() { return MediaType.get(mime); }
            @Override public long contentLength() { return size; }

            @Override public void writeTo(BufferedSink sink) throws IOException {
                checkActive();
                // The multipart writer owns the sink and still has to write its closing boundary.
                var output = new FilterOutputStream(sink.outputStream()) {
                    private long sent;
                    private int last;

                    @Override public void write(byte[] bytes, int offset, int count) throws IOException {
                        out.write(bytes, offset, count);
                        sent += count;
                        int percent = (int) Math.min(99, sent * 100 / size);
                        if (percent > last) {
                            last = percent;
                            progress.accept(percent);
                        }
                    }
                };
                try (FileInputStream input = new FileInputStream(file)) {
                    MediaTransfer.copy(input, output, size, size, MediaUpload.this::cancelled);
                }
            }
        };
    }

    private static String fileId(ResponseBody body, Kind kind, long size) throws IOException {
        if (body == null || body.contentLength() > MAX_RECEIPT_BYTES
                || body.source().request(MAX_RECEIPT_BYTES + 1L)) {
            throw new IOException("Missing or oversized upload receipt");
        }
        try {
            JSONObject dto = new JSONObject(body.string());
            Object id = dto.get("fileId");
            Object bytes = dto.get("sizeBytes");
            if (id instanceof String && kind.name().equals(dto.get("kind"))
                    && (bytes instanceof Long || bytes instanceof Integer)
                    && ((Number) bytes).longValue() == size) {
                long value = Long.parseLong((String) id);
                if (value > 0 && Long.toString(value).equals(id)) return (String) id;
            }
        } catch (JSONException | NumberFormatException malformed) {
            // Never include server data in an error shown to the caller.
        }
        throw new IOException("Invalid upload receipt");
    }
}
