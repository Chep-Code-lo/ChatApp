package com.example.chatapp.auth;

import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InterruptedIOException;
import javax.net.ssl.SSLException;

final class LoginApi {
    static final String URL = "https://api.hackerlo.online/api/v1/auth/login";

    // Implement with the shared OkHttp client. No Bearer, redirects or automatic retries.
    interface Transport {
        Cancel postJson(String url, String json, Callback callback);
    }
    interface Cancel { void cancel(); }
    interface Callback {
        void response(int status, String body, String retryAfter);
        void failure(IOException error);
    }

    enum Error {
        INVALID_CREDENTIALS, INCOMPLETE, RATE_LIMITED, VALIDATION, UNAVAILABLE,
        NETWORK, TIMEOUT, TLS, MALFORMED, HTTP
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
            accessToken = required(root, "accessToken");
            refreshToken = required(root, "refreshToken");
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

    private static String required(JSONObject obj, String key) throws JSONException {
        Object value = obj.get(key);
        if (!(value instanceof String) || ((String) value).isBlank()) {
            throw new JSONException("Missing or invalid field");
        }
        return (String) value;
    }

    static String request(String phone, String password) throws JSONException {
        return new JSONObject().put("phoneNumber", phone.strip()).put("password", password).toString();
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
            if (status == 403 && code.equals("REGISTRATION_INCOMPLETE")) return failed(Error.INCOMPLETE);
            if (status == 400 && code.equals("VALIDATION_ERROR")) return failed(Error.VALIDATION);
            return failed(Error.HTTP);
        } catch (JSONException | NumberFormatException invalid) {
            return failed(Error.MALFORMED);
        }
    }
}
