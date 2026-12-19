package com.example.chatapp.core.storage;

import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.example.chatapp.core.network.ApiClient;
import com.example.chatapp.core.utils.Constants;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import okhttp3.Call;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONException;
import org.json.JSONObject;

/** A stored credential is only a candidate until /users/me confirms its owner. */
public final class SessionRestore extends ViewModel {
    public enum State { CHECKING, LOGIN, VERIFIED, UNAVAILABLE }

    private final MutableLiveData<State> state = new MutableLiveData<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Call.Factory calls;
    private volatile Call pending;
    private volatile boolean closed;
    private AuthSessionManager.Handle verified;

    public SessionRestore() {
        this(ApiClient.HTTP);
    }

    SessionRestore(Call.Factory calls) {
        this.calls = calls;
    }

    public LiveData<State> state() { return state; }

    public AuthSessionManager.Handle verified() {
        return verified != null && verified.get() != null ? verified : null;
    }

    public void check(AuthSessionManager sessions) {
        if (closed || (state.getValue() != null && state.getValue() != State.UNAVAILABLE)) return;
        state.setValue(State.CHECKING);
        worker.execute(() -> {
            try {
                AuthSessionManager.Handle handle = sessions.restore();
                String access = handle == null ? null : handle.get();
                State result = SessionManager.usable(access) ? verify(handle, access) : State.LOGIN;
                main.post(() -> {
                    if (closed) return;
                    if (handle != sessions.currentHandle() || (access != null && !access.equals(handle.get()))) {
                        state.setValue(State.UNAVAILABLE);
                        return;
                    }
                    if (result == State.VERIFIED) verified = handle;
                    state.setValue(result);
                });
            } catch (IOException | JSONException | RuntimeException error) {
                main.post(() -> {
                    if (!closed) state.setValue(State.UNAVAILABLE);
                });
            } finally {
                pending = null;
            }
        });
    }

    private State verify(AuthSessionManager.Handle handle, String access) throws IOException, JSONException {
        Call call = calls.newCall(new Request.Builder()
                .url(Constants.BACKEND_ORIGIN.resolve("/api/v1/users/me").toString())
                .header("Authorization", "Bearer " + access).get().build());
        pending = call;
        if (closed || !access.equals(handle.get())) return State.UNAVAILABLE;
        try (Response response = call.execute()) {
            if (response.code() == 401 || response.code() == 403) return State.LOGIN;
            if (response.code() != 200 || response.body() == null) return State.UNAVAILABLE;
            JSONObject profile = new JSONObject(response.body().string());
            return Long.toString(handle.accountId).equals(profile.opt("userId")) ? State.VERIFIED : State.LOGIN;
        }
    }

    @Override protected void onCleared() {
        closed = true;
        Call call = pending;
        if (call != null) call.cancel();
        worker.shutdownNow();
    }
}
