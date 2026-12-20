package com.example.chatapp.auth.profile;

import com.example.chatapp.core.network.ApiClient;
import com.example.chatapp.core.utils.Constants;
import com.example.chatapp.auth.SessionRenewal;
import com.example.chatapp.core.storage.AuthSessionManager;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.MultipartBody;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSink;
import org.json.JSONException;
import org.json.JSONObject;

/** All calls belong to one login. Never resolve a different user's token on retry. */
public final class AccountApi {
    // Shares the app connection pool. Redirects and automatic retries stay disabled.
    private static final OkHttpClient HTTP = ApiClient.HTTP.newBuilder()
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(45, TimeUnit.SECONDS).build();
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    static final int LIMIT = 10 * 1024 * 1024;
    private final Supplier<String> token;
    private final Call.Factory calls;
    private AuthSessionManager.Handle owner;
    private java.util.function.Predicate<String> renew;
    private boolean restoring;
    private volatile Call running;
    private volatile boolean cancelled;

    public AccountApi(AuthSessionManager sessions, AuthSessionManager.Handle handle) {
        this(handle, HTTP, previous -> SessionRenewal.refresh(sessions, handle, previous));
    }

    AccountApi(AuthSessionManager.Handle handle, Call.Factory calls,
               java.util.function.Predicate<String> renew) {
        this(handle, calls);
        this.owner = handle;
        this.renew = renew;
    }

    public boolean verify() throws Exception {
        restoring = true;
        try {
            return Long.toString(owner.accountId).equals(profile().get("userId"));
        } catch (Failure failure) {
            if (failure.status == 401 || failure.status == 403) return false;
            throw failure;
        }
    }

    public JSONObject profile() throws Exception {
        return json("/users/me", "GET", null, 200);
    }
    AccountApi(Supplier<String> token, Call.Factory calls) {
        this.token = token;
        this.calls = calls;
    }

    public void cancel() {
        cancelled = true;
        Call call = running;
        if (call != null) call.cancel();
    }

    static final class Failure extends IOException {
        final int status;
        final String code;
        final int retry;
        /** The token was renewed, but a one-shot body could not be replayed by this client. */
        final boolean renewed;
        Failure(int status, String code, int retry) {
            this(status, code, retry, false);
        }
        Failure(int status, String code, int retry, boolean renewed) {
            this.status = status;
            this.code = code;
            this.retry = retry;
            this.renewed = renewed;
        }
    }

    private void check() throws IOException {
        if (cancelled || Thread.currentThread().isInterrupted() || token.get() == null)
            throw new InterruptedIOException();
    }

    private Response execute(String path, String method, RequestBody body, int expected) throws IOException {
        check();
        String access = token.get();
        if (access == null || access.isBlank()) throw new InterruptedIOException();
        Request request = new Request.Builder()
                .url(Constants.BACKEND_ORIGIN.resolve("/api/v1" + path).toString())
                .header("Authorization", "Bearer " + access).header("Cache-Control", "no-store")
                .method(method, body).build();
        running = calls.newCall(request);
        if (restoring) running.timeout().timeout(8, TimeUnit.SECONDS);
        check();
        Response response = running.execute();
        // A 401 is rejected before the server applies the change, so one replay is safe for writes too.
        if (response.code() == 401 && owner != null && !cancelled) {
            response.close();
            if (!renew.test(access)) throw new Failure(401, "", 0);
            check();
            String updated = owner.get();
            if (updated == null) throw new InterruptedIOException();
            // A streamed upload is consumed. The caller reopens its source and sends it once more.
            if (body != null && body.isOneShot()) throw new Failure(401, "", 0, true);
            running = calls.newCall(request.newBuilder().header("Authorization", "Bearer " + updated).build());
            if (restoring) running.timeout().timeout(8, TimeUnit.SECONDS);
            check();
            response = running.execute();
        }
        if (response.code() == expected && !cancelled && token.get() != null) return response;
        try (Response failed = response) {
            int retry = 0;
            String code = "";
            try { retry = Math.max(0, Integer.parseInt(failed.header("Retry-After", "0"))); }
            catch (NumberFormatException ignored) { }
            try {
                JSONObject error = new JSONObject(failed.peekBody(8192).string()).optJSONObject("error");
                if (error != null) code = error.optString("code", "");
            } catch (JSONException ignored) { }
            throw new Failure(failed.code(), code, retry);
        }
    }

    private JSONObject json(String path, String method, RequestBody body, int expected)
            throws IOException, JSONException {
        try (Response response = execute(path, method, body, expected)) {
            if (expected == 204) return null;
            ResponseBody result = response.body();
            if (result == null || result.source().request(65537)) throw new IOException();
            return new JSONObject(result.string());
        }
    }

    private static RequestBody body(JSONObject payload) {
        return RequestBody.create(payload.toString(), JSON);
    }

    public JSONObject settings() throws Exception {
        return settingsResponse(json("/users/me/settings", "GET", null, 200));
    }

    public JSONObject settings(String theme, String app, String translation) throws Exception {
        JSONObject patch = new JSONObject().put("theme", theme);
        if (app != null) patch.put("appLanguage", app);
        if (translation != null) patch.put("translationLanguage", translation);
        return settingsResponse(json("/users/me/settings", "PATCH", body(patch), 200));
    }

    static JSONObject settingsResponse(JSONObject data) throws JSONException {
        if (!Set.of("SYSTEM", "DARK", "LIGHT").contains(data.get("theme")))
            throw new JSONException("Invalid theme");
        for (String field : new String[]{"appLanguage", "translationLanguage"}) {
            Object code = data.get(field);
            if (!(code instanceof String) || !((String) code).matches("[a-zA-Z]+(-[a-zA-Z0-9]+)*"))
                throw new JSONException("Invalid language");
        }
        return data;
    }

    public void password(String current, String next) throws Exception {
        json("/users/me/password", "PUT", body(new JSONObject()
                .put("currentPassword", current).put("newPassword", next)), 204);
    }

    public void deleteAccount(String currentPassword) throws Exception {
        json("/users/me", "DELETE", body(new JSONObject().put("currentPassword", currentPassword)), 204);
    }

    public JSONObject totpStatus() throws Exception {
        return json("/users/me/2fa", "GET", null, 200);
    }

    public JSONObject setupTotp(String currentPassword) throws Exception {
        return json("/users/me/2fa/setup", "POST",
                body(new JSONObject().put("currentPassword", currentPassword)), 200);
    }

    public void enableTotp(String code) throws Exception {
        json("/users/me/2fa/enable", "POST", body(new JSONObject().put("code", code)), 204);
    }

    public void disableTotp(String currentPassword, String code) throws Exception {
        json("/users/me/2fa/disable", "POST", body(new JSONObject()
                .put("currentPassword", currentPassword).put("code", code)), 204);
    }

    void update(long account, String name, String bio) throws Exception {
        JSONObject patch = new JSONObject().put("displayName", name)
                .put("bio", bio.isEmpty() ? JSONObject.NULL : bio);
        JSONObject profile = json("/users/me", "PATCH", body(patch), 200);
        if (!Long.toString(account).equals(profile.get("userId")) || profile.getString("displayName").isBlank())
            throw new IOException();
    }

    void avatar(String id) throws Exception {
        if (id == null) json("/users/me/avatar", "DELETE", null, 204);
        else json("/users/me/avatar", "PUT", body(new JSONObject().put("fileId", id)), 204);
    }

    void cover(String id) throws Exception {
        if (id == null) json("/users/me/cover", "DELETE", null, 204);
        else json("/users/me/cover", "PUT", body(new JSONObject().put("fileId", id)), 204);
    }

    byte[] thumbnail(long id) throws IOException {
        if (id <= 0) throw new IOException();
        try (Response response = execute("/files/" + id + "/thumbnail", "GET", null, 200)) {
            ResponseBody body = response.body();
            if (body == null || body.source().request(1024 * 1024 + 1L)) throw new IOException();
            return body.bytes();
        }
    }

    String upload(InputStream input, String mime, java.util.function.IntConsumer progress) throws Exception {
        if (input == null || mime == null || !Set.of("image/jpeg", "image/png", "image/webp").contains(mime))
            throw new Failure(415, "", 0);
        String ext = mime.equals("image/jpeg") ? "jpg" : mime.substring(6);
        class Image extends RequestBody {
            int count;
            @Override public MediaType contentType() { return MediaType.get(mime); }
            @Override public void writeTo(BufferedSink sink) throws IOException {
                byte[] buffer = new byte[16384];
                int n;
                while ((n = input.read(buffer)) != -1) {
                    check();
                    if (n > LIMIT - count) throw new Failure(413, "", 0);
                    sink.write(buffer, 0, n);
                    count += n;
                    progress.accept(count);
                }
                if (count == 0) throw new Failure(415, "", 0);
            }
        }
        Image image = new Image();
        MultipartBody form = new MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("kind", "IMAGE").addFormDataPart("file", "avatar." + ext, image).build();
        RequestBody once = new RequestBody() {
            @Override public boolean isOneShot() { return true; }
            @Override public MediaType contentType() { return form.contentType(); }
            @Override public void writeTo(BufferedSink sink) throws IOException { form.writeTo(sink); }
        };
        JSONObject receipt = json("/files", "POST", once, 201);
        Object id = receipt.get("fileId");
        if (!(id instanceof String) || !((String) id).matches("[1-9][0-9]{0,18}")
                || !"IMAGE".equals(receipt.get("kind")) || receipt.getLong("sizeBytes") != image.count
                || image.count == 0) throw new IOException();
        return (String) id;
    }
}
