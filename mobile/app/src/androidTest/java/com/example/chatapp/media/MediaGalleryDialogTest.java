package com.example.chatapp.media;

import static androidx.test.espresso.Espresso.onView;
import static androidx.test.espresso.action.ViewActions.click;
import static androidx.test.espresso.matcher.RootMatchers.isPlatformPopup;
import static androidx.test.espresso.matcher.ViewMatchers.withText;
import static org.junit.Assert.*;

import android.app.Instrumentation;
import android.content.Intent;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.view.View;
import android.view.inspector.WindowInspector;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.RecyclerView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.test.runner.lifecycle.ActivityLifecycleCallback;
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry;
import androidx.test.runner.lifecycle.Stage;
import com.example.chatapp.auth.LoginActivity;
import com.example.chatapp.R;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

/** Opens the gallery through the picker. The interceptor handles every request without network access. */
public class MediaGalleryDialogTest {
    private static final URI ORIGIN = URI.create("https://media.invalid");
    private static final String LIST = "/api/v1/conversations/81/attachments?type=FILE&limit=20";
    private static final String CONTENT = "/api/v1/files/9007199254740993/content";
    private static final String IMAGES = "/api/v1/conversations/81/attachments?type=IMAGE&limit=20";
    private static final String IMAGE = "/api/v1/files/91/";
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger handoffs = new AtomicInteger();
    private final CountDownLatch secondStarted = new CountDownLatch(1);
    private final CountDownLatch releaseSecond = new CountDownLatch(1);
    private final CountDownLatch secondFinished = new CountDownLatch(1);
    private volatile int secondStatus = 200;
    private volatile int contentStatus = 206;
    private volatile byte[] jpeg;
    private volatile boolean blockSecond;
    private final AtomicBoolean active = new AtomicBoolean(true);
    private Object login = new Object();
    private ActivityScenario<LoginActivity> screen;
    private MediaFileSource files;
    private final ActivityLifecycleCallback rebind = (activity, stage) -> {
        if (activity instanceof LoginActivity && stage == Stage.CREATED) bind((LoginActivity) activity);
    };

    private Runnable bind(LoginActivity host) {
        return MediaPickerDialog.bind(host, login, 5, 81, files, item -> handoffs.incrementAndGet());
    }

    @Before public void setup() {
        OkHttpClient client = new OkHttpClient.Builder().followRedirects(false)
                .dns(host -> { throw new AssertionError("Unexpected DNS lookup"); })
                .addInterceptor(chain -> localResponse(chain.request())).build();
        files = new MediaFileSource(5, ORIGIN, client, path -> new Request.Builder()
                .url(ORIGIN + "/api/v1" + path).header("Authorization", "Bearer test-only"), active::get);
        runner.runOnMainSync(() -> ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(rebind));
        screen = ActivityScenario.launch(new Intent(runner.getTargetContext(), LoginActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        screen.onActivity(host -> bind(host).run());
        runner.waitForIdleSync();
        screen.onActivity(host -> {
            View button = picker(host).requireView().findViewById(R.id.mediaFilesButton);
            assertTrue(button.isShown());
            assertTrue(button.performClick());
        });
        await(host -> rowNamed(host, 0, "notes.txt"));
        assertGet(0, LIST);
    }

    @After public void cleanup() {
        releaseSecond.countDown();
        runner.runOnMainSync(() -> ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(rebind));
        if (screen != null) screen.close();
        assertEquals(0, handoffs.get());
    }

    private Response localResponse(Request request) throws IOException {
        requests.add(request);
        String route = request.url().toString();
        Response.Builder response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("local");
        if (route.equals(ORIGIN + CONTENT)) {
            if (contentStatus == 416) {
                return response.code(416).header("Content-Range", "bytes */5")
                        .body(ResponseBody.create("{}", MediaType.get("application/json"))).build();
            }
            return response.code(206).header("Content-Range", "bytes 0-4/5")
                    .body(ResponseBody.create("hello", MediaType.get("text/plain"))).build();
        }
        String json;
        int code = 200;
        if (route.equals(ORIGIN + LIST)) {
            json = page("72", "9007199254740993", "notes.txt", "next-2");
        } else if (route.equals(ORIGIN + IMAGES) && jpeg != null) {
            json = "{\"items\":[{\"messageId\":\"14\",\"createdAt\":\"2026-12-17T18:15:45Z\","
                    + "\"attachment\":{\"fileId\":\"91\",\"kind\":\"IMAGE\",\"originalName\":\"photo.jpg\","
                    + "\"mimeType\":\"image/jpeg\",\"sizeBytes\":" + jpeg.length
                    + ",\"thumbnailAvailable\":true}}],\"hasMore\":false,\"nextCursor\":null}";
        } else if (jpeg != null && (route.equals(ORIGIN + IMAGE + "thumbnail") || route.equals(ORIGIN + IMAGE + "content"))) {
            return response.code(200).body(ResponseBody.create(jpeg, MediaType.get("image/jpeg"))).build();
        } else if (route.equals(ORIGIN + LIST + "&cursor=next-2")) {
            secondStarted.countDown();
            try {
                if (blockSecond && !releaseSecond.await(10, TimeUnit.SECONDS)) throw new IOException("Test timeout");
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
                throw new IOException(stopped);
            } finally {
                secondFinished.countDown();
            }
            code = secondStatus;
            json = code == 200 ? page("71", "42", "review.txt", "next-3") : "{}";
        } else {
            throw new IOException("Unexpected gallery request");
        }
        return response.code(code).body(ResponseBody.create(json, MediaType.get("application/json"))).build();
    }

    private static String page(String message, String id, String name, String cursor) {
        return "{\"items\":[{\"messageId\":\"" + message + "\",\"senderId\":\"5\","
                + "\"createdAt\":\"2026-12-17T18:15:45Z\",\"attachment\":{\"fileId\":\"" + id + "\","
                + "\"kind\":\"FILE\",\"originalName\":\"" + name + "\",\"mimeType\":\"text/plain\","
                + "\"sizeBytes\":5,\"thumbnailAvailable\":false}}],\"nextCursor\":\"" + cursor + "\",\"hasMore\":true}";
    }

    private void assertGet(int index, String path) {
        Request request = requests.get(index);
        assertEquals("GET", request.method());
        assertEquals(ORIGIN + path, request.url().toString());
        assertEquals("Bearer test-only", request.header("Authorization"));
    }

    private static Fragment picker(LoginActivity host) {
        return host.getSupportFragmentManager().findFragmentByTag("media.picker");
    }

    private static View gallery(LoginActivity host) {
        return picker(host).getChildFragmentManager().findFragmentByTag("media.gallery").requireView();
    }

    private static RecyclerView list(LoginActivity host) {
        return gallery(host).findViewById(R.id.mediaFileContainer);
    }

    private static boolean rowNamed(LoginActivity host, int position, String name) {
        RecyclerView.ViewHolder row = list(host).findViewHolderForAdapterPosition(position);
        return row != null && name.contentEquals(row.itemView.<TextView>findViewById(R.id.mediaItemName).getText());
    }

    private void await(Predicate<LoginActivity> condition) {
        long deadline = SystemClock.uptimeMillis() + 6000;
        AtomicBoolean done = new AtomicBoolean();
        while (SystemClock.uptimeMillis() < deadline) {
            screen.onActivity(host -> done.set(condition.test(host)));
            if (done.get()) return;
            SystemClock.sleep(30);
        }
        fail("Timed out waiting for gallery UI after " + requests.size() + " requests");
    }

    private void loadMore() {
        screen.onActivity(host -> {
            View more = gallery(host).findViewById(R.id.mediaFileMore);
            assertTrue(more.isShown() && more.isEnabled());
            assertTrue(more.performClick());
        });
    }

    @Test public void localSearchAndTwoPagesSurviveRecreationWithoutLoadingAnotherPage() {
        loadMore();
        await(host -> list(host).getAdapter().getItemCount() == 2);
        assertGet(1, LIST + "&cursor=next-2");
        screen.onActivity(host -> gallery(host).<EditText>findViewById(R.id.mediaFileSearch).setText("ReViEw"));
        await(host -> list(host).getAdapter().getItemCount() == 1 && rowNamed(host, 0, "review.txt"));
        screen.onActivity(host -> gallery(host).<EditText>findViewById(R.id.mediaFileSearch).setText(""));
        await(host -> list(host).getAdapter().getItemCount() == 2);
        screen.recreate();
        await(host -> list(host).getAdapter().getItemCount() == 2 && rowNamed(host, 0, "notes.txt"));
        screen.onActivity(host -> assertTrue(gallery(host).findViewById(R.id.mediaFileMore).isEnabled()));
        assertEquals(2, requests.size());
    }

    @Test public void forbiddenNextPageClearsPreviouslyVisibleFiles() {
        denyNextPage(403);
    }

    @Test public void rotationDuringLoadDoesNotRepeatTheCursorRequest() throws Exception {
        blockSecond = true;
        loadMore();
        assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
        screen.recreate();
        releaseSecond.countDown();
        await(host -> rowNamed(host, 1, "review.txt"));
        assertEquals(2, requests.size());
        assertGet(1, LIST + "&cursor=next-2");
    }

    @Test public void sessionLostDuringLoadDismissesPickerAndGalleryWithoutDisplayingResponse() throws Exception {
        blockSecond = true;
        loadMore();
        assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
        active.set(false);
        releaseSecond.countDown();
        assertTrue(secondFinished.await(5, TimeUnit.SECONDS));
        await(host -> picker(host) == null);
        assertEquals(2, requests.size());
    }

    @Test public void lostMembershipClearsPreviouslyVisibleFiles() {
        denyNextPage(404);
    }

    private void denyNextPage(int status) {
        secondStatus = status;
        loadMore();
        await(host -> list(host).getAdapter().getItemCount() == 0
                && gallery(host).findViewById(R.id.mediaFileEmpty).isShown());
        assertGet(1, LIST + "&cursor=next-2");
        screen.onActivity(host -> assertEquals(host.getString(R.string.media_gallery_denied),
                gallery(host).<TextView>findViewById(R.id.mediaFileEmpty).getText().toString()));
        assertEquals(2, requests.size());
    }

    @Test public void laterLoginForSameAccountCannotReceiveOldGalleryPage() throws Exception {
        blockSecond = true;
        loadMore();
        assertTrue(secondStarted.await(5, TimeUnit.SECONDS));
        screen.onActivity(host -> {
            login = new Object();
            bind(host);
        });
        await(host -> picker(host) == null);
        releaseSecond.countDown();
        assertTrue(secondFinished.await(5, TimeUnit.SECONDS));
        runner.waitForIdleSync();
        screen.onActivity(host -> assertNull(picker(host)));
        assertEquals(2, requests.size());
    }

    private static View preview() {
        for (View window : WindowInspector.getGlobalWindowViews()) {
            View hint = window.findViewById(R.id.mediaPreviewHint);
            if (hint != null && hint.isShown()) return window;
        }
        return null;
    }

    @Test public void textRowOpensAuthenticatedRangePreviewAndClosesBackToGallery() {
        screen.onActivity(host -> list(host).findViewHolderForAdapterPosition(0).itemView.performClick());
        await(host -> {
            View window = preview();
            return window != null && "hello".contentEquals(window.<TextView>findViewById(R.id.mediaPreviewHint).getText());
        });
        assertGet(1, CONTENT);
        assertEquals("bytes=0-", requests.get(1).header("Range"));
        screen.onActivity(host -> preview().findViewById(R.id.backButton).performClick());
        await(host -> preview() == null && rowNamed(host, 0, "notes.txt"));
        assertEquals(2, requests.size());
    }

    @Test public void invalidRangeCanOnlyRetryAfterExplicitClick() {
        contentStatus = 416;
        screen.onActivity(host -> list(host).findViewHolderForAdapterPosition(0).itemView.performClick());
        await(host -> preview() != null && host.getString(R.string.media_preview_range)
                .contentEquals(preview().<TextView>findViewById(R.id.mediaPreviewError).getText()));
        assertEquals(2, requests.size());
        contentStatus = 206;
        screen.onActivity(host -> preview().findViewById(R.id.mediaPreviewOpenButton).performClick());
        await(host -> preview() != null && "hello".contentEquals(
                preview().<TextView>findViewById(R.id.mediaPreviewHint).getText()));
        assertEquals(3, requests.size());
        assertGet(2, CONTENT);
    }

    @Test public void imageFilterUsesThumbnailFirstAndFetchesOriginalOnlyOnClick() {
        Bitmap fixture = Bitmap.createBitmap(48, 32, Bitmap.Config.ARGB_8888);
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            assertTrue(fixture.compress(Bitmap.CompressFormat.JPEG, 90, bytes));
            jpeg = bytes.toByteArray();
        } finally {
            fixture.recycle();
        }
        screen.onActivity(host -> gallery(host).findViewById(R.id.actionButton).performClick());
        onView(withText(R.string.media_image_generic)).inRoot(isPlatformPopup()).perform(click());
        await(host -> rowNamed(host, 0, "photo.jpg") && list(host).findViewHolderForAdapterPosition(0)
                .itemView.<ImageView>findViewById(R.id.mediaItemThumbnail).getDrawable() != null);
        assertEquals(3, requests.size());
        assertGet(1, IMAGES);
        assertGet(2, IMAGE + "thumbnail");
        assertNull(requests.get(2).header("Range"));
        screen.onActivity(host -> list(host).findViewHolderForAdapterPosition(0).itemView.performClick());
        await(host -> {
            for (View window : WindowInspector.getGlobalWindowViews()) {
                ImageView image = window.findViewById(R.id.mediaPreviewImage);
                if (image != null && image.isShown() && image.getDrawable() != null) return true;
            }
            return false;
        });
        assertGet(3, IMAGE + "content");
        assertEquals("bytes=0-", requests.get(3).header("Range"));
    }
}
