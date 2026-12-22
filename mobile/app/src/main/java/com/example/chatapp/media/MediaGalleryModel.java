package com.example.chatapp.media;

import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.example.chatapp.media.MediaGalleryState.Kind;
import com.example.chatapp.media.MediaGalleryState.Request;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import okhttp3.Call;
import okhttp3.Response;
import org.json.JSONObject;

/** Retains the cursor and the current page request during rotation. No host or credentials are saved. */
public final class MediaGalleryModel extends ViewModel {
    final MutableLiveData<MediaGalleryState> pages = new MutableLiveData<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private MediaGalleryState gallery;
    private MediaFileSource session;
    private PageLoad pending;
    private int failureStatus;

    MediaGalleryState start(long conversationId, Kind initial, MediaFileSource files) {
        if (gallery == null) {
            session = files;
            gallery = new MediaGalleryState(conversationId, initial);
        }
        return gallery;
    }

    boolean sameSession(MediaFileSource files) {
        return session == files;
    }

    int failureStatus() {
        return failureStatus;
    }

    void reset(Kind kind) {
        if (pending != null) pending.cancel();
        pending = null;
        failureStatus = 0;
        gallery.reset(kind);
    }

    void load(MediaFileSource source, MediaGalleryDialog.Loader loader) {
        Request request = gallery.begin();
        if (request == null) return;
        failureStatus = 0;
        if (loader != null) {
            // The existing standalone gallery may use a host-managed JSON queue.
            loader.get(request.path, page -> complete(request, source, page, 0),
                    status -> complete(request, source, null, status));
        } else {
            PageLoad job = new PageLoad();
            pending = job;
            worker.execute(() -> {
                try {
                    JSONObject page = job.fetch(source, request);
                    main.post(() -> complete(request, source, page, 0));
                } catch (IOException | RuntimeException failure) {
                    int status = failure instanceof MediaFileSource.HttpFailure
                            ? ((MediaFileSource.HttpFailure) failure).status : 0;
                    main.post(() -> complete(request, source, null, status));
                }
            });
        }
        pages.setValue(gallery);
    }

    private void complete(Request request, MediaFileSource source, JSONObject page, int status) {
        if (!gallery.current(request)) return;
        pending = null;
        if (source != null && !source.active()) {
            gallery.fail(request);
            failureStatus = 401;
        } else if (page == null) {
            gallery.fail(request);
            failureStatus = status;
        } else {
            MediaGalleryPage.apply(gallery, request, page);
        }
        pages.setValue(gallery);
    }

    @Override protected void onCleared() {
        if (gallery != null) reset(gallery.kind());
        worker.shutdownNow();
    }

    private static final class PageLoad {
        private volatile boolean cancelled;
        private volatile Call call;

        JSONObject fetch(MediaFileSource source, Request request) throws IOException {
            if (cancelled) return null;
            call = source.galleryCall(request);
            if (cancelled) call.cancel();
            try (Response response = call.execute()) {
                return MediaFileSource.readGalleryPage(response);
            } finally {
                call = null;
            }
        }

        void cancel() {
            cancelled = true;
            Call running = call;
            if (running != null) running.cancel();
        }
    }
}
