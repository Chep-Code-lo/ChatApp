package com.example.chatapp.core.push;

import com.example.chatapp.auth.SessionRenewal;
import com.example.chatapp.core.network.ApiClient;
import com.example.chatapp.core.storage.AuthSessionManager;
import com.example.chatapp.core.utils.Constants;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONException;
import org.json.JSONObject;

/** Blocking requests for one signed-in session. Push data never supplies the server origin. */
final class PushApi {
    static final class HttpFailure extends IOException {
        final int status;
        final long retryAfterMillis;

        HttpFailure(int status, String retryAfter) {
            super("Push HTTP " + status);
            this.status = status;
            long seconds = 0;
            if (retryAfter != null) {
                try {
                    seconds = Math.max(0, Long.parseLong(retryAfter.trim()));
                } catch (NumberFormatException malformed) {
                    try {
                        seconds = Math.max(0, java.time.ZonedDateTime.parse(retryAfter,
                                java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME).toEpochSecond()
                                - java.time.Instant.now().getEpochSecond());
                    } catch (java.time.format.DateTimeParseException ignored) {
                        // Fall back to the local delay.
                    }
                }
            }
            retryAfterMillis = TimeUnit.SECONDS.toMillis(seconds);
        }

        boolean retryable() { return status == 408 || status == 429 || status >= 500 && status < 600; }
    }

    interface Renewal {
        boolean refresh(AuthSessionManager sessions, AuthSessionManager.Handle owner, String rejected)
                throws IOException;
    }

    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final int MAX_JSON_BYTES = 64 * 1024;
    private final AuthSessionManager sessions;
    private final Call.Factory calls;
    private final Renewal renewal;

    PushApi(AuthSessionManager sessions) {
        this(sessions, ApiClient.HTTP, SessionRenewal::refresh);
    }

    PushApi(AuthSessionManager sessions, Call.Factory calls, Renewal renewal) {
        this.sessions = sessions;
        this.calls = calls;
        this.renewal = renewal;
    }

    void register(AuthSessionManager.Handle owner, UUID deviceId, String token) throws IOException, JSONException {
        if (deviceId == null || token == null || !token.matches("[!-~]{1,512}")) throw new java.net.ProtocolException("Invalid registration");
        String payload = new JSONObject().put("platform", "ANDROID").put("fcmToken", token).toString();
        execute(owner, "/users/me/devices/" + deviceId, RequestBody.create(payload, JSON));
    }

    JSONObject call(AuthSessionManager.Handle owner, long callId) throws IOException, JSONException {
        if (callId <= 0) throw new IOException();
        JSONObject data = execute(owner, "/calls/" + callId, null);
        if (!Long.toString(callId).equals(data.opt("callId"))) throw new IOException();
        return data;
    }

    JSONObject room(AuthSessionManager.Handle owner, long roomId) throws IOException, JSONException {
        if (roomId <= 0) throw new IOException();
        JSONObject data = execute(owner, "/call-rooms/" + roomId, null);
        if (!Long.toString(roomId).equals(data.opt("roomId"))) throw new IOException();
        return data;
    }

    JSONObject invitation(AuthSessionManager.Handle owner, PushEvent event) throws IOException, JSONException {
        if (!event.friendRequest() || event.actor == owner.accountId) throw new IOException();
        var items = execute(owner, "/friend-activity?view=received&peer=" + event.actor + "&limit=1", null)
                .getJSONArray("items");
        return items.length() == 0 ? null : items.getJSONObject(0);
    }

    JSONObject message(AuthSessionManager.Handle owner, long messageId) throws IOException, JSONException {
        if (messageId <= 0) throw new IOException();
        JSONObject data = execute(owner, "/messages/" + messageId, null);
        if (!Long.toString(messageId).equals(data.opt("messageId"))) throw new IOException();
        return data;
    }

    // The list is ordered by userId. Stop when the actor is passed or absent.
    JSONObject reaction(AuthSessionManager.Handle owner, PushEvent event) throws IOException, JSONException {
        String path = "/messages/" + event.id + "/reactions?limit=50";
        String cursor = null;
        long deadline = android.os.SystemClock.elapsedRealtime() + 6500;
        for (int page = 0; page < 6 && android.os.SystemClock.elapsedRealtime() < deadline; page++) {
            JSONObject result = execute(owner, cursor == null ? path : path + "&cursor=" + android.net.Uri.encode(cursor), null);
            var items = result.getJSONArray("items");
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                long id = PushEvent.id(item.opt("userId"));
                if (id == event.actor && item.opt("emoji") instanceof String
                        && !item.getString("emoji").isBlank()) return item;
                if (id > event.actor) return null;
            }
            if (!result.optBoolean("hasMore") || result.isNull("nextCursor")) return null;
            String next = result.getString("nextCursor");
            if (next.isBlank() || next.equals(cursor)) return null;
            cursor = next;
        }
        return null;
    }

    private String access(AuthSessionManager.Handle owner) throws IOException {
        if (owner == null || owner != sessions.currentHandle() || Thread.currentThread().isInterrupted())
            throw new InterruptedIOException();
        String value = owner.get();
        if (value == null || !value.matches("[!-~]+")) throw new InterruptedIOException();
        return value;
    }

    private JSONObject execute(AuthSessionManager.Handle owner, String path, RequestBody body)
            throws IOException, JSONException {
        Request.Builder request = new Request.Builder()
                .url(Constants.BACKEND_ORIGIN.resolve("/api/v1" + path).toString())
                .header("Cache-Control", "no-store");
        if (body != null) request.put(body);
        for (int attempt = 0; attempt < 2; attempt++) {
            String token = access(owner);
            Call call = calls.newCall(request.header("Authorization", "Bearer " + token).build());
            call.timeout().timeout(8, TimeUnit.SECONDS);
            try (Response response = call.execute()) {
                if (response.code() == (body == null ? 200 : 204)) {
                    JSONObject result = body == null ? readJson(response.body()) : null;
                    access(owner);
                    return result;
                }
                if (attempt != 0 || response.code() != 401 || !expired(response)) {
                    throw new HttpFailure(response.code(), response.header("Retry-After"));
                }
            }
            // Close the rejected response before joining Auth's per-session refresh.
            access(owner);
            if (!renewal.refresh(sessions, owner, token)) throw new HttpFailure(401, null);
        }
        throw new IOException();
    }

    private static JSONObject readJson(ResponseBody body) throws IOException, JSONException {
        if (body == null || body.source().request(MAX_JSON_BYTES + 1L)) throw new IOException();
        return new JSONObject(body.string());
    }

    private static boolean expired(Response response) throws IOException {
        try {
            JSONObject error = new JSONObject(response.peekBody(8192).string()).optJSONObject("error");
            return error != null && "TOKEN_EXPIRED".equals(error.opt("code"));
        } catch (JSONException malformed) {
            return false;
        }
    }
}
