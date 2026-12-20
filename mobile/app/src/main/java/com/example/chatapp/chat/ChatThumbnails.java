package com.example.chatapp.chat;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** In-memory previews scoped to one conversation screen and login. */
final class ChatThumbnails {
    private final ChatData data;
    private final BooleanSupplier active;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(40), new ThreadPoolExecutor.DiscardOldestPolicy());
    private final LruCache<String, Bitmap> cache = new LruCache<>(6);

    ChatThumbnails(ChatData data, BooleanSupplier active) {
        this.data = data;
        this.active = active;
        workers.allowCoreThreadTimeOut(true);
    }

    static void clear(ImageView view) {
        if (view.getTag() instanceof WeakReference<?>) ((WeakReference<?>) view.getTag()).clear();
        view.setTag(null);
        view.setImageDrawable(null);
        view.setVisibility(View.GONE);
    }

    void avatar(ImageView view, String name, long fileId) {
        clear(view);
        view.setImageDrawable(new InitialsDrawable(name));
        view.setVisibility(View.VISIBLE);
        if (fileId > 0) load(view, Long.toString(fileId));
    }

    void load(ImageView view, String fileId) {
        load(view, fileId, false);
    }

    void load(ImageView view, String fileId, boolean pending) {
        if (workers.isShutdown() || !active.getAsBoolean()) return;
        Bitmap cached = cache.get(fileId);
        if (cached != null) {
            show(view, cached);
            return;
        }
        // A recycled view invalidates this request without retaining its Activity.
        WeakReference<ImageView> target = new WeakReference<>(view);
        view.setTag(target);
        request(target, fileId, pending ? 0 : MAX_RETRIES);
    }

    private static final int MAX_RETRIES = 4;

    private void request(WeakReference<ImageView> target, String fileId, int attempt) {
        ImageView view = target.get();
        if (view == null || view.getTag() != target || workers.isShutdown() || !active.getAsBoolean()) return;
        workers.execute(() -> {
            if (target.get() == null || workers.isShutdown() || !active.getAsBoolean()) return;
            try {
                Bitmap bitmap = decode(data.imageThumbnail(fileId));
                if (bitmap == null || workers.isShutdown() || target.get() == null) return;
                main.post(() -> {
                    ImageView current = target.get();
                    if (current == null || current.getTag() != target || workers.isShutdown()
                            || !active.getAsBoolean()) return;
                    cache.put(fileId, bitmap);
                    show(current, bitmap);
                });
            } catch (ChatData.ApiError error) {
                // The server generates thumbnails after upload. Retry only the pending
                // thumbnail, never the full file. Recycling invalidates the target.
                if (error.status == 404 && attempt < MAX_RETRIES && !workers.isShutdown()) {
                    main.postDelayed(() -> request(target, fileId, attempt + 1), 1000L << attempt);
                }
            } catch (IOException | RuntimeException unavailable) {
                // Keep the file metadata visible. Never fetch the original as a fallback.
            }
        });
    }

    private static Bitmap decode(byte[] bytes) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        int edge = Math.max(options.outWidth, options.outHeight);
        if (options.outWidth <= 0 || options.outHeight <= 0 || edge > 4096) return null;
        options.inJustDecodeBounds = false;
        options.inSampleSize = 1;
        while (edge > 512 * options.inSampleSize) options.inSampleSize *= 2;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    private static void show(ImageView view, Bitmap bitmap) {
        view.setImageBitmap(bitmap);
        view.setVisibility(View.VISIBLE);
    }

    void close() {
        workers.shutdownNow();
        main.removeCallbacksAndMessages(null);
        cache.evictAll();
    }
}
