package com.example.chatapp.auth;

import android.widget.Toast;
import com.example.chatapp.R;
import com.example.chatapp.core.navigation.NavigationHelper;
import com.example.chatapp.core.network.ApiClient;
import com.example.chatapp.core.storage.AndroidSessions;
import com.example.chatapp.core.storage.AuthSessionManager;
import java.io.IOException;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSink;

/** Adapts the existing Auth screen to the app's HTTP client and navigation. */
public final class LoginIntegration implements LoginActivity.Services {
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private final Call.Factory calls;

    public static void install() {
        LoginActivity.services = new LoginIntegration(ApiClient.HTTP);
    }

    LoginIntegration(Call.Factory calls) {
        this.calls = calls;
    }

    @Override public LoginApi.Transport transport() {
        return (url, json, callback) -> {
            if (!LoginApi.URL.equals(url)) throw new SecurityException("Unexpected login endpoint");
            RequestBody body = new RequestBody() {
                @Override public MediaType contentType() { return JSON; }
                @Override public boolean isOneShot() { return true; }
                @Override public void writeTo(BufferedSink sink) throws IOException { sink.writeUtf8(json); }
            };
            Call call = calls.newCall(new Request.Builder().url(url).post(body).build());
            call.enqueue(new Callback() {
                @Override public void onFailure(Call request, IOException error) {
                    if (!request.isCanceled()) callback.failure(error);
                }

                @Override public void onResponse(Call request, Response response) {
                    try (response) {
                        String text = response.body() == null ? "" : response.body().string();
                        if (!request.isCanceled()) {
                            callback.response(response.code(), text, response.header("Retry-After"));
                        }
                    } catch (IOException error) {
                        onFailure(request, error);
                    }
                }
            });
            return call::cancel;
        };
    }

    @Override public void acceptSession(LoginActivity source, AuthSessionManager.Handle handle) {
        if (handle == null || AndroidSessions.get(source).currentHandle() != handle
                || source.isFinishing() || source.isDestroyed()) return;
        try {
            if (calls == ApiClient.HTTP) LoginActivity.acceptVerifiedSession(source, handle);
            else NavigationHelper.onAuthenticated(source, handle.accountId, handle);
        } catch (IllegalArgumentException invalid) {
            Toast.makeText(source, R.string.auth_login_malformed, Toast.LENGTH_SHORT).show();
        }
    }
}
