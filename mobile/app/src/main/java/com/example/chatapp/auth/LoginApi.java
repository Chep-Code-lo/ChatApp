package com.example.chatapp.auth;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.SSLException;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

final class LoginApi {
    static final String URL = "https://api.hackerlo.online/api/v1/auth/login";
    static final String LOGOUT_URL = "https://api.hackerlo.online/api/v1/auth/logout";

    // Public authentication requests must never inherit a signed-in Bearer interceptor.
    interface Transport {
        Cancel postJson(String url, String json, Callback callback);
    }
    interface Cancel { void cancel(); }
    interface Callback {
        void response(int status, String body, String retryAfter);
        void failure(IOException error);
    }

    static final class HttpTransport implements Transport {
        private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
        private final OkHttpClient client;

        HttpTransport(OkHttpClient.Builder builder) {
            client = builder.followRedirects(false).followSslRedirects(false)
                    .retryOnConnectionFailure(false).callTimeout(15, TimeUnit.SECONDS).build();
        }

        @Override public Cancel postJson(String url, String json, Callback callback) {
            if (!URL.equals(url) && !LOGOUT_URL.equals(url))
                throw new SecurityException("Unexpected session endpoint");
            Request request = new Request.Builder().url(url)
                    .post(RequestBody.create(json, JSON)).build();
            Call call = client.newCall(request);
            call.enqueue(new okhttp3.Callback() {
                @Override public void onFailure(Call call, IOException error) {
                    callback.failure(error);
                }

                @Override public void onResponse(Call call, Response response) {
                    try (Response closed = response) {
                        ResponseBody body = closed.body();
                        callback.response(closed.code(), body == null ? "" : body.string(),
                                closed.header("Retry-After"));
                    } catch (IOException error) {
                        callback.failure(error);
                    }
                }
            });
            return call::cancel;
        }
    }

    enum Error {
        INVALID_CREDENTIALS, INCOMPLETE, TWO_FACTOR_REQUIRED, INVALID_TOTP_CODE, RATE_LIMITED,
        VALIDATION, UNAVAILABLE, NETWORK, TIMEOUT, TLS, MALFORMED, HTTP
    }

    static final class Session {
        final long accountId;
        final String displayName, avatarFileId, accessToken, refreshToken;

        private Session(JSONObject root) throws JSONException {
            JSONObject user = root.getJSONObject("user");
            String id = required(user, "userId");
            if (!id.matches("[0-9]{1,19}")) throw new JSONException("Invalid user ID");
            accountId = Long.parseLong(id);
            if (accountId <= 0) throw new JSONException("Invalid user ID");
            displayName = required(user, "displayName");
            avatarFileId = user.isNull("avatarFileId") ? null : required(user, "avatarFileId");
            accessToken = token(root, "accessToken");
            refreshToken = token(root, "refreshToken");
        }

        private static String token(JSONObject root, String key) throws JSONException {
            String value = required(root, key);
            if (!value.matches("[!-~]+")) throw new JSONException("Invalid session token");
            return value;
        }
    }

    static final class Result {
        final Session session;
        final Error error;
        final int retrySeconds;

        private Result(Session session, Error error, int retrySeconds) {
            this.session = session;
            this.error = error;
            this.retrySeconds = retrySeconds;
        }
    }

    private LoginApi() {}

    static void revoke(Transport transport, String refresh, Runnable unconfirmed) {
        try {
            String json = new JSONObject().put("refreshToken", refresh).toString();
            transport.postJson(LOGOUT_URL, json, new Callback() {
                @Override public void response(int status, String body, String retryAfter) {
                    if (status != 204) unconfirmed.run();
                }
                @Override public void failure(IOException failure) { unconfirmed.run(); }
            });
        } catch (JSONException | SecurityException failure) {
            unconfirmed.run();
        }
    }

    private static String required(JSONObject obj, String key) throws JSONException {
        Object value = obj.get(key);
        if (!(value instanceof String) || ((String) value).isBlank()) {
            throw new JSONException("Missing or invalid field");
        }
        return (String) value;
    }

    static String request(String phone, String password) throws JSONException {
        return request(phone, password, null);
    }

    static String request(String phone, String password, String totpCode) throws JSONException {
        JSONObject body = new JSONObject().put("phoneNumber", phone.strip()).put("password", password);
        if (totpCode != null && !totpCode.isBlank()) body.put("totpCode", totpCode.strip());
        return body.toString();
    }

    static Result failure(IOException error) {
        return failed(error instanceof SSLException ? Error.TLS
                : error instanceof InterruptedIOException ? Error.TIMEOUT : Error.NETWORK);
    }

    private static Result failed(Error error) {
        return new Result(null, error, 0);
    }

    static Result parse(int status, String body, String retryAfter) {
        if (status == 429) {
            int seconds = 0;
            try {
                if (retryAfter != null) seconds = Math.max(0, Integer.parseInt(retryAfter.trim()));
            } catch (NumberFormatException ignored) {
                // The backend emits delta seconds. Never schedule an automatic retry.
            }
            return new Result(null, Error.RATE_LIMITED, seconds);
        }
        if (status == 503) return failed(Error.UNAVAILABLE);
        if (status != 200 && status != 400 && status != 401 && status != 403) return failed(Error.HTTP);
        try {
            JSONObject root = new JSONObject(body == null ? "" : body);
            if (status == 200) return new Result(new Session(root), null, 0);
            String code = required(root.getJSONObject("error"), "code");
            if (status == 401 && code.equals("INVALID_CREDENTIALS")) return failed(Error.INVALID_CREDENTIALS);
            if (status == 401 && code.equals("INVALID_TOTP_CODE")) return failed(Error.INVALID_TOTP_CODE);
            if (status == 403 && code.equals("REGISTRATION_INCOMPLETE")) return failed(Error.INCOMPLETE);
            if (status == 403 && code.equals("TWO_FACTOR_REQUIRED")) return failed(Error.TWO_FACTOR_REQUIRED);
            if (status == 400 && code.equals("VALIDATION_ERROR")) return failed(Error.VALIDATION);
            return failed(Error.HTTP);
        } catch (JSONException | NumberFormatException invalid) {
            return failed(Error.MALFORMED);
        }
    }
}
