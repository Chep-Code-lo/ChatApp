package com.example.chatapp.media;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Intent;
import android.net.Uri;
import android.os.SystemClock;
import android.provider.MediaStore;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.lifecycle.Lifecycle;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleCallback;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import com.example.chatapp.auth.LoginActivity;
import com.example.chatapp.R;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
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

/** Exercises the real picker callbacks and host recreation with a private, unpublished document. */
public class MediaPickerDialogTest {
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final ContentResolver resolver = runner.getTargetContext().getContentResolver();
    private final AtomicInteger posts = new AtomicInteger();
    private final AtomicInteger results = new AtomicInteger();
    private final AtomicReference<MediaPickerDialog.UploadedAttachment> receipt = new AtomicReference<>();
    private final CountDownLatch sending = new CountDownLatch(1);
    private final CountDownLatch reply = new CountDownLatch(1);
    private final CountDownLatch returned = new CountDownLatch(1);
    private volatile int status = 201;
    private Object login = new Object();
    private ActivityScenario<LoginActivity> screen;
    private MediaFileSource source;
    private Uri document;
    private final Instrumentation.ActivityMonitor picker = new Instrumentation.ActivityMonitor() {
        @Override public Instrumentation.ActivityResult onStartActivity(Intent intent) {
            if (MediaStore.ACTION_PICK_IMAGES.equals(intent.getAction())) {
                return new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null);
            }
            if (!Intent.ACTION_OPEN_DOCUMENT.equals(intent.getAction())) return null;
            assertTrue(intent.hasCategory(Intent.CATEGORY_OPENABLE));
            assertTrue(Arrays.asList(intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)).contains("text/plain"));
            return new Instrumentation.ActivityResult(Activity.RESULT_OK, new Intent().setData(document));
        }
    };
    private final ActivityLifecycleCallback rebind = (activity, stage) -> {
        if (activity instanceof LoginActivity && stage == Stage.CREATED) bind((LoginActivity) activity);
    };

    private MediaPickerDialog.ChatPicker bind(LoginActivity host) {
        if (host.findViewById(R.id.chatAttachmentPreview) == null) {
            // Keep the test host intact so its lifecycle callbacks can still reach its own views.
            FrameLayout container = new FrameLayout(host);
            container.setId(R.id.chatAttachmentPreview);
            View composer = new View(host);
            composer.setId(R.id.chatComposerBar);
            host.addContentView(composer, new FrameLayout.LayoutParams(1, 1));
            host.addContentView(container, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));
        }
        return MediaPickerDialog.bindChat(host, login, 5, 81, source, result -> {
            assertTrue(host.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED));
            results.incrementAndGet();
            receipt.set(result);
        });
    }

    @Before public void setup() throws Exception {
        ContentValues values = new ContentValues();
        values.put(MediaStore.MediaColumns.DISPLAY_NAME, "picker-" + System.nanoTime() + ".txt");
        values.put(MediaStore.MediaColumns.MIME_TYPE, "text/plain");
        values.put(MediaStore.MediaColumns.IS_PENDING, 1);
        document = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        assertNotNull(document);
        try (OutputStream out = resolver.openOutputStream(document)) {
            out.write("hello".getBytes(StandardCharsets.UTF_8));
        }
        URI origin = URI.create("https://media.invalid");
        OkHttpClient client = new OkHttpClient.Builder().followRedirects(false)
                .dns(host -> { throw new AssertionError("Unexpected network call"); })
                .addInterceptor(chain -> {
                    posts.incrementAndGet();
                    chain.request().body().writeTo(new Buffer());
                    sending.countDown();
                    try {
                        if (!reply.await(20, TimeUnit.SECONDS)) throw new IOException("Test timed out");
                    } catch (InterruptedException interrupted) {
                        throw new IOException(interrupted);
                    }
                    returned.countDown();
                    return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                            .code(status).message("local").body(ResponseBody.create(
                                    "{\"fileId\":\"9007199254740993\",\"kind\":\"FILE\",\"sizeBytes\":5}",
                                    MediaType.get("application/json"))).build();
                }).build();
        source = new MediaFileSource(5, origin, client, path -> new Request.Builder()
                .url(origin + "/api/v1" + path).header("Authorization", "Bearer test-only"), () -> true);
        runner.addMonitor(picker);
        runner.runOnMainSync(() -> ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(rebind));
        screen = ActivityScenario.launch(new Intent(runner.getTargetContext(), LoginActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }

    @After public void cleanup() {
        reply.countDown();
        runner.removeMonitor(picker);
        runner.runOnMainSync(() -> ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(rebind));
        if (screen != null) screen.close();
        if (document != null) resolver.delete(document, null, null);
    }

    private static View root(LoginActivity host) {
        return host.getSupportFragmentManager().findFragmentByTag("media.picker").requireView();
    }

    private void await(BooleanSupplier done) {
        long deadline = SystemClock.uptimeMillis() + 6000;
        while (!done.getAsBoolean()) {
            if (SystemClock.uptimeMillis() > deadline) fail("Timed out waiting for picker state");
            SystemClock.sleep(30);
        }
    }

    private void waitForButton(int id, int text) {
        await(() -> {
            AtomicReference<Boolean> visible = new AtomicReference<>(false);
            screen.onActivity(host -> {
                TextView view = root(host).findViewById(id);
                visible.set(view.isShown() && host.getString(text).contentEquals(view.getText()));
            });
            return visible.get();
        });
    }

    private void begin() throws Exception {
        screen.onActivity(host -> {
            MediaPickerDialog.ChatPicker picker = bind(host);
            picker.open(false);
            picker.open(false);
            assertEquals(1, host.getSupportFragmentManager().getFragments().size());
        });
        waitForButton(R.id.mediaUploadConfirm, R.string.chat_send);
        screen.onActivity(host -> {
            View view = root(host);
            assertEquals("hello", view.<TextView>findViewById(R.id.mediaUploadExcerpt).getText().toString());
            assertEquals(0, posts.get());
            View confirm = view.findViewById(R.id.mediaUploadConfirm);
            confirm.performClick();
            confirm.performClick();
        });
        assertTrue(sending.await(5, TimeUnit.SECONDS));
        assertEquals(1, posts.get());
    }

    @Test public void recreationAndBackgroundCompletionDeliverOnceToCurrentHost() throws Exception {
        begin();
        screen.recreate();
        waitForButton(R.id.mediaUploadDiscard, R.string.media_upload_cancel);
        screen.moveToState(Lifecycle.State.CREATED);
        reply.countDown();
        assertTrue(returned.await(5, TimeUnit.SECONDS));
        runner.waitForIdleSync();
        assertNull(receipt.get());
        screen.moveToState(Lifecycle.State.RESUMED);
        await(() -> receipt.get() != null);
        assertEquals("9007199254740993", receipt.get().fileId);
        assertEquals("FILE", receipt.get().type);
        assertEquals(5, receipt.get().accountId);
        assertEquals(81, receipt.get().conversationId);
        assertEquals(5, receipt.get().sizeBytes);
        screen.recreate();
        assertEquals(1, results.get());
        assertEquals(1, posts.get());
    }

    @Test public void cancelledPhotoPickerAndExplicitRetryAfterTransientError() throws Exception {
        screen.onActivity(host -> bind(host).open(true));
        runner.waitForIdleSync();
        status = 503;
        reply.countDown();
        begin();
        waitForButton(R.id.mediaUploadConfirm, R.string.media_file_retry);
        assertNull(receipt.get());
        status = 201;
        screen.onActivity(host -> root(host).findViewById(R.id.mediaUploadConfirm).performClick());
        await(() -> results.get() == 1);
        assertEquals(2, posts.get());
    }

    @Test public void discardIgnoresLateResponseAndRestoresComposer() throws Exception {
        begin();
        screen.onActivity(host -> root(host).findViewById(R.id.mediaUploadDiscard).performClick());
        reply.countDown();
        assertTrue(returned.await(5, TimeUnit.SECONDS));
        runner.waitForIdleSync();
        screen.onActivity(host -> {
            assertNull(host.getSupportFragmentManager().findFragmentByTag("media.picker"));
            assertTrue(host.findViewById(R.id.chatComposerBar).isShown());
        });
        assertNull(receipt.get());
    }

    @Test public void laterLoginForSameAccountCannotInheritAnUpload() throws Exception {
        begin();
        screen.onActivity(host -> {
            login = new Object();
            bind(host);
        });
        reply.countDown();
        assertTrue(returned.await(5, TimeUnit.SECONDS));
        runner.waitForIdleSync();
        screen.onActivity(host -> assertNull(host.getSupportFragmentManager().findFragmentByTag("media.picker")));
        assertNull(receipt.get());
    }

    @Test public void changingConversationDiscardsThePendingHandoff() throws Exception {
        begin();
        screen.onActivity(host -> MediaPickerDialog.bindChat(host, login, 5, 82, source, receipt::set));
        reply.countDown();
        assertTrue(returned.await(5, TimeUnit.SECONDS));
        runner.waitForIdleSync();
        screen.onActivity(host -> assertNull(host.getSupportFragmentManager().findFragmentByTag("media.picker")));
        assertNull(receipt.get());
    }

    @Test public void forbiddenUploadDoesNotOfferRetryOrReturnAnId() throws Exception {
        status = 403;
        reply.countDown();
        begin();
        waitForButton(R.id.mediaUploadStatus, R.string.media_upload_denied);
        screen.onActivity(host -> assertFalse(root(host).findViewById(R.id.mediaUploadConfirm).isShown()));
        assertEquals(1, posts.get());
        assertNull(receipt.get());
    }
}
