package com.example.chatapp.media;

import android.content.ContentResolver;
import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.CancellationSignal;
import android.provider.OpenableColumns;
import android.webkit.MimeTypeMap;
import com.example.chatapp.media.MediaGalleryState.Kind;
import java.io.File;
import java.io.FileOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.Locale;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/** One private snapshot shared by the preview and upload, independent of the picker grant. */
final class MediaSelection implements AutoCloseable {
    private static final int EDGE = 1024;
    private static final String PROCESS_PREFIX = "pick-" + UUID.randomUUID() + "-";

    static final class Invalid extends IOException {
        final boolean tooLarge;

        Invalid(boolean tooLarge) {
            super(tooLarge ? "Attachment too large" : "Invalid attachment");
            this.tooLarge = tooLarge;
        }
    }

    final File file;
    final long sizeBytes;
    final String name;
    final String mime;
    final Kind kind;
    final Bitmap thumbnail;
    final String excerpt;

    private MediaSelection(File file, String name, String mime, Kind kind, Bitmap thumbnail, String excerpt) {
        this.file = file;
        this.sizeBytes = file.length();
        this.name = name;
        this.mime = mime;
        this.kind = kind;
        this.thumbnail = thumbnail;
        this.excerpt = excerpt;
    }

    static String[] documentTypes() {
        return MediaFileSource.DOCUMENTS.toArray(new String[0]);
    }

    static MediaSelection prepare(Context app, Uri uri, boolean visual, CancellationSignal signal,
                                  BooleanSupplier cancelled) throws IOException {
        checkCancelled(cancelled);
        if (uri == null || !ContentResolver.SCHEME_CONTENT.equals(uri.getScheme())
                || uri.getAuthority() == null || uri.getAuthority().isBlank()) throw new Invalid(false);
        ContentResolver resolver = app.getContentResolver();
        File snapshot = null;
        boolean ready = false;
        try {
            String type = resolver.getType(uri);
            if (type == null) throw new Invalid(false);
            String mime = type.split(";", 2)[0].strip().toLowerCase(Locale.ROOT);
            Kind kind = visual ? (mime.startsWith("image/") ? Kind.IMAGE : Kind.VIDEO) : Kind.FILE;
            if (!MediaFileSource.supported(kind, mime)) throw new Invalid(false);

            String name = null;
            long size = -1;
            String[] columns = {OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE};
            try (Cursor cursor = resolver.query(uri, columns, null, signal)) {
                if (cursor != null && cursor.moveToFirst()) {
                    int n = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME);
                    int s = cursor.getColumnIndex(OpenableColumns.SIZE);
                    if (n >= 0 && !cursor.isNull(n)) name = cursor.getString(n);
                    if (s >= 0 && !cursor.isNull(s)) size = cursor.getLong(s);
                }
            }
            long limit = MediaTransfer.limit(kind, false);
            if (size > limit || size == 0 || size < -1) throw new Invalid(size > limit);
            checkCancelled(cancelled);
            snapshot = createSnapshot(app.getCacheDir());
            try (AssetFileDescriptor descriptor = resolver.openAssetFileDescriptor(uri, "r", signal)) {
                if (descriptor == null) throw new IOException("Cannot read selection");
                try (InputStream input = descriptor.createInputStream();
                     FileOutputStream output = new FileOutputStream(snapshot)) {
                    signal.setOnCancelListener(() -> {
                        try { input.close(); } catch (IOException ignored) { }
                    });
                    MediaTransfer.copy(checkLimit(input, limit), output, size, limit, cancelled);
                } finally {
                    signal.setOnCancelListener(null);
                }
            }
            checkCancelled(cancelled);
            Bitmap thumbnail = null;
            String excerpt = null;
            if (kind == Kind.IMAGE) {
                BitmapFactory.Options bounds = new BitmapFactory.Options();
                bounds.inJustDecodeBounds = true;
                BitmapFactory.decodeFile(snapshot.getPath(), bounds);
                if (!mime.equals(bounds.outMimeType)) throw new Invalid(false);
                checkDimensions(bounds.outWidth, bounds.outHeight);
                thumbnail = MediaPreviewContent.image(snapshot, EDGE);
            } else if (kind == Kind.VIDEO) {
                thumbnail = videoFrame(snapshot);
            } else if ("text/plain".equals(mime)) {
                excerpt = MediaPreviewContent.excerpt(snapshot);
            } else if ("application/pdf".equals(mime)) {
                try {
                    thumbnail = MediaPreviewContent.firstPage(snapshot);
                } catch (IOException | RuntimeException ignored) {
                    // A password-protected PDF can still be attached without a preview.
                }
            }
            checkCancelled(cancelled);
            MediaSelection selection = new MediaSelection(snapshot, safeName(name, mime), mime, kind,
                    thumbnail, excerpt);
            ready = true;
            return selection;
        } catch (SecurityException | IllegalArgumentException failure) {
            throw new IOException("Cannot read selection", failure);
        } finally {
            if (!ready && snapshot != null) snapshot.delete();
        }
    }

    private static File createSnapshot(File cache) throws IOException {
        File directory = new File(cache, "media-selections");
        if (!directory.mkdirs() && !directory.isDirectory()) throw new IOException("Cache unavailable");
        // A killed process cannot close its snapshots. Keep concurrent selections in this process.
        File[] old = directory.listFiles((dir, name) -> name.startsWith("pick-")
                && !name.startsWith(PROCESS_PREFIX) && name.endsWith(".tmp"));
        if (old != null) for (File file : old) file.delete();
        return File.createTempFile(PROCESS_PREFIX, ".tmp", directory);
    }

    // MediaTransfer rejects both a misreported length and overflow. Distinguish the latter for the UI.
    private static InputStream checkLimit(InputStream input, long limit) {
        return new FilterInputStream(input) {
            private long remaining = limit;

            @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                int count = super.read(bytes, offset, length);
                if (count > remaining) throw new Invalid(true);
                if (count > 0) remaining -= count;
                return count;
            }
        };
    }

    private static String safeName(String supplied, String mime) {
        String name = supplied == null ? "" : supplied.replace('\\', '/');
        name = name.substring(name.lastIndexOf('/') + 1).replaceAll("[\\p{Cc}\\p{Cf}\"]", "_").strip();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) {
            String extension = MimeTypeMap.getSingleton().getExtensionFromMimeType(mime);
            return extension == null ? "attachment" : "attachment." + extension;
        }
        if (name.codePointCount(0, name.length()) <= 255) return name;
        int dot = name.lastIndexOf('.');
        String suffix = dot > 0 && name.length() - dot <= 16 ? name.substring(dot) : "";
        return name.substring(0, name.offsetByCodePoints(0, 255 - suffix.codePointCount(0, suffix.length()))) + suffix;
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws InterruptedIOException {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) throw new InterruptedIOException();
    }

    private static void checkDimensions(int width, int height) throws Invalid {
        if (width <= 0 || height <= 0 || (long) width * height > 16_777_216L) throw new Invalid(false);
    }

    private static Bitmap videoFrame(File file) throws IOException {
        try (MediaMetadataRetriever retriever = new MediaMetadataRetriever()) {
            retriever.setDataSource(file.getPath());
            if (!"video/mp4".equals(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_MIMETYPE))) {
                throw new Invalid(false);
            }
            int width = Integer.parseInt(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            int height = Integer.parseInt(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            checkDimensions(width, height);
            double scale = Math.min(1d, (double) EDGE / Math.max(width, height));
            Bitmap frame = retriever.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                    Math.max(1, (int) (width * scale)), Math.max(1, (int) (height * scale)));
            if (frame == null) throw new Invalid(false);
            return frame;
        } catch (RuntimeException malformed) {
            throw new Invalid(false);
        }
    }

    @Override public void close() {
        file.delete();
    }
}
