package com.example.chatapp.auth.profile;

import android.app.Application;
import android.content.ContentResolver;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.SystemClock;
import androidx.lifecycle.AndroidViewModel;
import androidx.lifecycle.MutableLiveData;
import com.example.chatapp.R;
import com.example.chatapp.core.storage.AndroidSessions;
import com.example.chatapp.core.storage.AuthSessionManager;
import java.io.InputStream;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;

/** A retained request, scoped to the Activity and the exact authenticated session. */
public final class AccountWork extends AndroidViewModel {
    public interface Task { JSONObject run(AccountApi api) throws Exception; }
    public static final class Result {
        public final JSONObject data;
        public final int error;
        public final String groups;
        public final long retryAt;
        Result(JSONObject data, int error, int seconds) {
            this(data, error, seconds, null);
        }
        Result(JSONObject data, int error, int seconds, String groups) {
            this.groups = groups;
            this.data = data;
            this.error = error;
            retryAt = seconds > 0 ? SystemClock.elapsedRealtime() + seconds * 1000L : 0;
        }
    }
    private final AuthSessionManager.Handle owner;
    private final AccountApi api;
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    public final MutableLiveData<Result> result = new MutableLiveData<>();
    final MutableLiveData<Integer> bytes = new MutableLiveData<>();
    final MutableLiveData<Bitmap> thumbnail = new MutableLiveData<>();
    private boolean busy;
    private Uri uploaded;
    private String pendingId;
    private boolean thumbnailRequested;

    public AccountWork(Application application) {
        super(application);
        owner = AndroidSessions.get(application).currentHandle();
        api = new AccountApi(AndroidSessions.get(application), owner);
    }

    public boolean active() { return owner != null && owner.get() != null; }
    public boolean busy() { return busy; }
    public void consume() {
        busy = false;
        result.setValue(null);
    }

    public void start(Task task) {
        if (busy || !active()) return;
        busy = true;
        worker.execute(() -> {
            Result reply;
            try {
                reply = new Result(task.run(api), 0, 0);
            } catch (AccountApi.Failure failure) {
                reply = new Result(null, error(failure), failure.retry, failure.groups);
            } catch (Exception failure) {
                reply = new Result(null, R.string.auth_account_network, 0);
            }
            if (active()) result.postValue(reply);
        });
    }

    private static int error(AccountApi.Failure failure) {
        if ("STORAGE_QUOTA_EXCEEDED".equals(failure.code)) return R.string.storage_account_full;
        if (failure.status == 507) return R.string.storage_server_full;
        if ("OWNER_MUST_TRANSFER".equals(failure.code)) return R.string.auth_owner_transfer;
        if ("AVATAR_AFTER_PROFILE".equals(failure.code)) return R.string.auth_avatar_partial;
        if ("INVALID_CURRENT_PASSWORD".equals(failure.code)) return R.string.auth_wrong_current;
        switch (failure.status) {
            case 400: return R.string.auth_register_validation;
            case 401: return R.string.auth_account_expired;
            case 413: return R.string.auth_avatar_size;
            case 415: return R.string.auth_avatar_format;
            case 429: return R.string.auth_request_limit;
            default: return R.string.auth_account_failed;
        }
    }

    void loadAvatar(long id) {
        if (thumbnailRequested || id <= 0 || !active()) return;
        thumbnailRequested = true;
        worker.execute(() -> {
            try {
                Bitmap bitmap = decode(api.thumbnail(id));
                if (active()) thumbnail.postValue(bitmap);
            } catch (Exception ignored) { /* Keep initials. */ }
        });
    }

    public static Bitmap decode(byte[] bytes) {
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        options.inSampleSize = 1;
        while (Math.max(options.outWidth, options.outHeight) / options.inSampleSize > 512)
            options.inSampleSize *= 2;
        options.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    void save(String name, String bio, boolean changed, Uri photo, boolean remove) {
        start(client -> {
            if (photo != null && !photo.equals(uploaded)) {
                pendingId = upload(client, photo);
                uploaded = photo;
            }
            if (changed) client.update(owner.accountId, name, bio);
            try {
                if (photo != null) client.avatar(pendingId);
                else if (remove) client.avatar(null);
            } catch (Exception failed) {
                if (changed) throw new AccountApi.Failure(0, "AVATAR_AFTER_PROFILE", 0);
                throw failed;
            }
            return null;
        });
    }

    public void saveCover(Uri photo) {
        start(client -> {
            if (photo != null && !photo.equals(uploaded)) {
                pendingId = upload(client, photo);
                uploaded = photo;
            }
            String file = photo == null ? null : pendingId;
            client.cover(file);
            uploaded = null;
            pendingId = null;
            return new JSONObject().put("coverFileId", file == null ? JSONObject.NULL : file);
        });
    }

    // The token may expire while the picker is open. Reopen the image once after a renewal.
    private String upload(AccountApi client, Uri photo) throws Exception {
        ContentResolver resolver = getApplication().getContentResolver();
        for (int attempt = 0; ; attempt++) {
            try (InputStream stream = resolver.openInputStream(photo)) {
                return client.upload(stream, resolver.getType(photo), bytes::postValue);
            } catch (AccountApi.Failure failure) {
                if (attempt > 0 || !failure.renewed) throw failure;
            }
        }
    }

    @Override protected void onCleared() {
        api.cancel();
        worker.shutdownNow();
    }
}
