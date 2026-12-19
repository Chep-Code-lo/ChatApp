package com.example.chatapp.group;

import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import java.io.IOException;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONArray;
import org.json.JSONObject;

/** Activity-scoped, memory only. Never save the one-time token in instance state. */
public final class PendingInvite extends ViewModel {
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    final MutableLiveData<Boolean> completed = new MutableLiveData<>();
    private Object session;
    private long group;
    private JSONObject result;
    private Exception failure;
    private boolean running;
    private int generation;

    boolean running() { return running; }

    void bind(Object owner, long id) {
        if (owner == null || session != owner || group != id) {
            clear();
            session = owner;
            group = id;
        }
    }

    void create(Callable<JSONObject> request) {
        if (session == null || running || result != null) return;
        running = true;
        int version = ++generation;
        worker.execute(() -> {
            try {
                JSONObject value = request.call();
                if (value == null || value.getLong("inviteId") <= 0 || value.isNull("inviteToken")
                        || !GroupInvite.validToken(value.getString("inviteToken"))) {
                    throw new IOException("Invalid invite");
                }
                GroupInvite.localExpiry(value.getString("expiresAt"));
                main.post(() -> finish(version, value, null));
            } catch (Exception error) {
                main.post(() -> finish(version, null, error));
            }
        });
    }

    private void finish(int version, JSONObject value, Exception error) {
        if (version != generation) return;
        running = false;
        result = value;
        failure = error;
        completed.setValue(true);
    }

    Exception takeFailure() {
        Exception error = failure;
        failure = null;
        return error;
    }

    JSONObject verified(boolean manager, JSONArray active, long me) {
        if (result == null) return null;
        if (manager && active != null) {
            for (int i = 0; i < active.length(); i++) {
                JSONObject link = active.optJSONObject(i);
                if (link != null && link.optLong("inviteId") == result.optLong("inviteId")
                        && link.optLong("createdBy") == me) return result;
            }
        }
        clear();
        return null;
    }

    void clear() {
        generation++;
        running = false;
        result = null;
        failure = null;
    }

    @Override protected void onCleared() {
        clear();
        worker.shutdownNow();
    }
}
