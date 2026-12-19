package com.example.chatapp.media;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.ContextWrapper;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.media.MediaGalleryState.Kind;
import java.io.File;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import okhttp3.OkHttpClient;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;

/** A local provider and private cache exercise the picker contract without grants or network access. */
@RunWith(AndroidJUnit4.class)
public class MediaSelectionTest {
    private static final Uri URI = Uri.parse("content://selection.test/picked");
    private final Context target = InstrumentationRegistry.getInstrumentation().getTargetContext();
    @Rule public final TemporaryFolder folder = new TemporaryFolder(target.getCacheDir());
    private final FixtureProvider provider = new FixtureProvider();
    private final CancellationSignal signal = new CancellationSignal();
    private Context app;
    private File staging;

    @Before public void setup() throws IOException {
        provider.source = folder.newFile("source");
        File cache = folder.newFolder("cache");
        staging = new File(cache, "media-selections");
        ContentResolver resolver = ContentResolver.wrap(provider);
        app = new ContextWrapper(target) {
            @Override public File getCacheDir() { return cache; }
            @Override public ContentResolver getContentResolver() { return resolver; }
        };
    }

    @Test public void unknownLengthUsesPrivateSnapshotAndSafeName() throws Exception {
        String text = "Tệp đính kèm";
        byte[] bytes = text.getBytes(StandardCharsets.UTF_8);
        Files.write(provider.source.toPath(), bytes);
        provider.name = "../folder\\ảnh\r\n\".txt";
        File snapshot;
        try (MediaSelection choice = MediaSelection.prepare(app, URI, false, signal, () -> false)) {
            snapshot = choice.file;
            assertEquals(staging, snapshot.getParentFile());
            assertEquals("ảnh___.txt", choice.name);
            assertEquals(Kind.FILE, choice.kind);
            assertEquals("text/plain", choice.mime);
            assertEquals(bytes.length, choice.sizeBytes);
            assertEquals(text, choice.excerpt);
            assertNull(choice.thumbnail);
            Files.write(provider.source.toPath(), new byte[]{1});
            assertArrayEquals(bytes, Files.readAllBytes(snapshot.toPath()));
        }
        assertFalse(snapshot.exists());
        assertTrue(provider.source.exists());
    }

    @Test public void scaledImageKeepsOriginalBytesAndOtherLiveSelections() throws Exception {
        provider.type = "image/png";
        Bitmap image = Bitmap.createBitmap(1600, 800, Bitmap.Config.ARGB_8888);
        try (FileOutputStream stream = new FileOutputStream(provider.source)) {
            assertTrue(image.compress(Bitmap.CompressFormat.PNG, 100, stream));
        } finally {
            image.recycle();
        }
        provider.size = provider.source.length();
        assertTrue(staging.mkdir());
        File orphan = new File(staging, "pick-previous-process.tmp");
        assertTrue(orphan.createNewFile());
        try (MediaSelection first = MediaSelection.prepare(app, URI, true, signal, () -> false);
             MediaSelection next = MediaSelection.prepare(app, URI, true, signal, () -> false)) {
            assertFalse(orphan.exists());
            assertTrue(next.file.exists());
            assertEquals(Kind.IMAGE, first.kind);
            assertEquals(1024, first.thumbnail.getWidth());
            assertEquals(512, first.thumbnail.getHeight());
            assertArrayEquals(Files.readAllBytes(provider.source.toPath()), Files.readAllBytes(first.file.toPath()));
        }
        assertEquals(0, staging.list().length);
    }

    @Test public void wrongPickerUnsupportedTypeAndFileUriAreRejectedBeforeOpening() {
        assertThrows(MediaSelection.Invalid.class, () -> MediaSelection.prepare(app, URI, true, signal, () -> false));
        provider.type = "image/png";
        assertThrows(MediaSelection.Invalid.class, () -> MediaSelection.prepare(app, URI, false, signal, () -> false));
        provider.type = "image/gif";
        assertThrows(MediaSelection.Invalid.class, () -> MediaSelection.prepare(app, URI, true, signal, () -> false));
        assertThrows(MediaSelection.Invalid.class, () ->
                MediaSelection.prepare(app, Uri.fromFile(provider.source), false, signal, () -> false));
        assertEquals(0, provider.opens);
    }

    @Test public void oversizedInputIsRejectedWithOrWithoutDeclaredLength() throws Exception {
        provider.type = "image/png";
        long bytes = MediaTransfer.limit(Kind.IMAGE, false) + 1;
        provider.size = bytes;
        assertTrue(assertThrows(MediaSelection.Invalid.class,
                () -> MediaSelection.prepare(app, URI, true, signal, () -> false)).tooLarge);
        assertEquals(0, provider.opens);
        provider.size = null;
        try (RandomAccessFile file = new RandomAccessFile(provider.source, "rw")) {
            file.setLength(bytes);
        }
        assertTrue(assertThrows(MediaSelection.Invalid.class,
                () -> MediaSelection.prepare(app, URI, true, signal, () -> false)).tooLarge);
        assertEquals(0, staging.list().length);
    }

    @Test public void cancellationDuringCopyAndIncompleteBodyRemovePartialFiles() throws Exception {
        Files.write(provider.source.toPath(), new byte[16384]);
        assertThrows(InterruptedIOException.class, () -> MediaSelection.prepare(app, URI, false, signal, () -> {
            File[] files = staging.listFiles();
            return files != null && files.length > 0 && files[0].length() > 0;
        }));
        assertEquals(0, staging.list().length);
        provider.size = provider.source.length() + 1;
        assertThrows(IOException.class, () -> MediaSelection.prepare(app, URI, false, signal, () -> false));
        assertEquals(0, staging.list().length);
    }

    @Test public void discardCancelsPendingProviderQueryBeforeOpeningFile() throws Exception {
        CountDownLatch querying = new CountDownLatch(1);
        CountDownLatch cancelled = new CountDownLatch(1);
        provider.onQuery = request -> {
            request.setOnCancelListener(cancelled::countDown);
            querying.countDown();
            try {
                if (!cancelled.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Provider timed out");
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            request.throwIfCanceled();
        };
        MediaPickerState state = new MediaPickerState();
        MediaFileSource source = new MediaFileSource(1, java.net.URI.create("https://media.invalid"),
                new OkHttpClient.Builder().followRedirects(false).build(),
                path -> { throw new AssertionError("Unexpected upload"); }, () -> true);
        var runner = InstrumentationRegistry.getInstrumentation();
        try {
            runner.runOnMainSync(() -> {
                state.start(new Object(), 1, 2);
                assertTrue(state.picking());
                state.prepare(app, URI, false, source);
            });
            assertTrue(querying.await(3, TimeUnit.SECONDS));
            runner.runOnMainSync(state::discard);
            assertTrue(cancelled.await(3, TimeUnit.SECONDS));
            assertEquals(MediaPickerState.Phase.CHOOSE, state.phase.getValue());
            assertEquals(0, provider.opens);
        } finally {
            runner.runOnMainSync(state::close);
        }
    }

    private static final class FixtureProvider extends ContentProvider {
        File source;
        String type = "text/plain";
        String name = "test.txt";
        Long size;
        int opens;
        Consumer<CancellationSignal> onQuery;

        @Override public boolean onCreate() { return true; }
        @Override public String getType(Uri uri) { return type; }
        @Override public Cursor query(Uri uri, String[] columns, Bundle args, CancellationSignal signal) {
            if (onQuery != null) onQuery.accept(signal);
            return query(uri, columns, null, null, null);
        }
        @Override public Cursor query(Uri uri, String[] projection, String where, String[] args, String order) {
            MatrixCursor cursor = new MatrixCursor(new String[]{OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE});
            cursor.addRow(new Object[]{name, size});
            return cursor;
        }
        @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
            opens++;
            return ParcelFileDescriptor.open(source, ParcelFileDescriptor.MODE_READ_ONLY);
        }
        @Override public Uri insert(Uri uri, ContentValues values) { throw new AssertionError(); }
        @Override public int delete(Uri uri, String selection, String[] args) { throw new AssertionError(); }
        @Override public int update(Uri uri, ContentValues values, String selection, String[] args) {
            throw new AssertionError();
        }
    }
}
