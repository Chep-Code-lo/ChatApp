package com.example.chatapp.core.storage;

import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MutableLiveData;
import androidx.lifecycle.ViewModel;
import com.example.chatapp.auth.SessionRenewal;
import com.example.chatapp.core.network.ApiClient;
import com.example.chatapp.core.utils.Constants;
import java.io.IOException;
import java.util.Objects;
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

    interface Renewal {
        boolean refresh(AuthSessionManager sessions, AuthSessionManager.Handle owner, String rejected)
                throws IOException;
    }

    private final MutableLiveData<State> state = new MutableLiveData<>();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Call.Factory calls;
    private final Renewal renewal;
    private volatile Call pending;
    private volatile boolean closed;
    private AuthSessionManager.Handle verified;

    public SessionRestore() {
        this(ApiClient.HTTP, SessionRenewal::refresh);
    }

    SessionRestore(Call.Factory calls, Renewal renewal) {
        this.calls = calls;
        this.renewal = renewal;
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
                verify(sessions, sessions.restore());
            } catch (IOException | JSONException | RuntimeException error) {
                main.post(() -> {
                    if (!closed) state.setValue(State.UNAVAILABLE);
                });
            }
        });
    }

    private void verify(AuthSessionManager sessions, AuthSessionManager.Handle handle)
            throws IOException, JSONException {
        // Only the first GET may trigger renewal. The second must verify the same owner.
        for (int attempt = 0; attempt < 2 && !closed; attempt++) {
            String access = handle == null ? null : handle.get();
            if (!SessionManager.usable(access)) {
                publish(sessions, handle, access, State.LOGIN);
                return;
            }
            Call call = calls.newCall(new Request.Builder()
                    .url(Constants.BACKEND_ORIGIN.resolve("/api/v1/users/me").toString())
                    .header("Authorization", "Bearer " + access)
                    .header("Cache-Control", "no-store").get().build());
            pending = call;
            try {
                if (closed) return;
                if (!access.equals(handle.get())) {
                    publish(sessions, handle, access, State.UNAVAILABLE);
                    return;
                }
                try (Response response = call.execute()) {
                    if (attempt != 0 || !expired(response)) {
                        publish(sessions, handle, access, profileState(response, handle.accountId));
                        return;
                    }
                }
            } finally {
                pending = null;
            }
            if (closed) return;
            // Auth serializes refresh per handle and owns rotation and invalidation.
            if (sessions.currentHandle() != handle || !renewal.refresh(sessions, handle, access)) {
                publish(sessions, handle, access, State.LOGIN);
                return;
            }
        }
    }

    private static boolean expired(Response response) throws IOException {
        if (response.code() != 401 || response.body() == null) return false;
        try {
            JSONObject error = new JSONObject(response.peekBody(8192).string()).optJSONObject("error");
            return error != null && "TOKEN_EXPIRED".equals(error.opt("code"));
        } catch (JSONException malformed) {
            return false;
        }
    }

    private static State profileState(Response response, long accountId) throws IOException, JSONException {
        if (response.code() == 401 || response.code() == 403) return State.LOGIN;
        if (response.code() != 200 || response.body() == null) return State.UNAVAILABLE;
        JSONObject profile = new JSONObject(response.body().string());
        return Long.toString(accountId).equals(profile.opt("userId")) ? State.VERIFIED : State.LOGIN;
    }

    private void publish(AuthSessionManager sessions, AuthSessionManager.Handle handle, String access, State result) {
        main.post(() -> {
            if (closed) return;
            AuthSessionManager.Handle current = sessions.currentHandle();
            if (current == null) {
                state.setValue(State.LOGIN);
            } else if (current != handle || !Objects.equals(access, current.get())) {
                state.setValue(State.UNAVAILABLE);
            } else {
                if (result == State.VERIFIED) verified = handle;
                state.setValue(result);
            }
        });
    }

    @Override protected void onCleared() {
        closed = true;
        Call call = pending;
        if (call != null) call.cancel();
        worker.shutdownNow();
    }
}
