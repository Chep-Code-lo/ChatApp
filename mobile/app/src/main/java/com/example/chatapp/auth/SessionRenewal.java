package com.example.chatapp.auth;

import com.example.chatapp.core.network.ApiClient;
import com.example.chatapp.core.storage.AuthSessionManager;
import com.example.chatapp.core.utils.Constants;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONObject;

/** Blocking work for Auth workers only. A new login gets a new handle and lock. */
public final class SessionRenewal {
    private static final OkHttpClient HTTP = ApiClient.HTTP.newBuilder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(15, TimeUnit.SECONDS).build();

    private SessionRenewal() {}

    public static boolean refresh(AuthSessionManager sessions, AuthSessionManager.Handle handle,
                                  String rejected) {
        return renew(sessions, handle, rejected, HTTP,
                () -> LoginActivity.appServices.tokenChanged(handle),
                () -> LoginActivity.appServices.invalidated(handle));
    }

    static boolean renew(AuthSessionManager sessions, AuthSessionManager.Handle handle, String rejected,
                         Call.Factory calls, Runnable changed, Runnable invalidated) {
        if (handle == null || rejected == null) return false;
        synchronized (handle) {
            if (handle.get() == null) return false;
            if (!rejected.equals(handle.get())) return true;
            String refresh = sessions.refreshToken(handle);
            if (refresh == null) return false;
            try {
                JSONObject next = exchange(calls, refresh);
                if (!sessions.rotate(handle, refresh, next.getString("accessToken"),
                        next.getString("refreshToken"))) return false;
            } catch (Exception uncertain) {
                // The server may have rotated the pair. Never submit the old refresh token again.
                try { sessions.clear(handle); } catch (IOException | RuntimeException ignored) { }
                invalidated.run();
                return false;
            }
            changed.run();
            return true;
        }
    }

    static JSONObject exchange(Call.Factory calls, String refresh) throws Exception {
        String payload = new JSONObject().put("refreshToken", refresh).toString();
        RequestBody body = RequestBody.create(payload, MediaType.get("application/json; charset=utf-8"));
        Request request = new Request.Builder()
                .url(Constants.BACKEND_ORIGIN.resolve("/api/v1/auth/refresh").toString())
                .post(new RequestBody() {
                    @Override public boolean isOneShot() { return true; }
                    @Override public MediaType contentType() { return body.contentType(); }
                    @Override public long contentLength() throws IOException { return body.contentLength(); }
                    @Override public void writeTo(okio.BufferedSink sink) throws IOException { body.writeTo(sink); }
                }).build();
        try (Response response = calls.newCall(request).execute()) {
            if (response.code() != 200 || response.body() == null || response.body().source().request(65537))
                throw new IOException();
            JSONObject next = new JSONObject(response.body().string());
            for (String key : new String[]{"accessToken", "refreshToken"}) {
                Object value = next.get(key);
                if (!(value instanceof String) || !((String) value).matches("[!-~]+")) throw new IOException();
            }
            if (refresh.equals(next.getString("refreshToken"))) throw new IOException();
            return next;
        }
    }
}
