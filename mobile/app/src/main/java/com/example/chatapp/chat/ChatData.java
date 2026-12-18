package com.example.chatapp.chat;

import android.net.Uri;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.MultipartBody;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.BufferedSink;
import okio.ForwardingSink;
import okio.Okio;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

final class ChatData {
    private static final String API_ROOT = "/api/v1";
    private static final String DIRECT_ROOT = API_ROOT + "/direct-chat";
    private static final String CONVERSATIONS = "/conversations";
    private static final String MESSAGES = "/messages";
    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int DEFAULT_MESSAGE_PAGE_SIZE = 30;
    private static final int MAX_PAGE_SIZE = 50;
    private static final int MAX_TEXT_LENGTH = 4000;

    private static final MediaType JSON = MediaType.get("application/json");
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .followRedirects(false)
            .pingInterval(20, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build();

    private final URI endpoint;
    private final Supplier<String> token;

    ChatData(URI endpoint, Supplier<String> token) {
        if (!"https".equalsIgnoreCase(endpoint.getScheme()) || endpoint.getHost() == null
                || endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null) {
            throw new IllegalArgumentException("Direct chat requires an HTTPS backend URL");
        }
        this.endpoint = endpoint;
        this.token = token;
    }

    JSONObject get(String path) throws IOException, JSONException {
        Request request = request(path)
                .get()
                .build();

        return execute(request);
    }

    JSONObject post(String path, JSONObject data) throws IOException, JSONException {
        Request request = request(path)
                .post(jsonBody(data))
                .build();

        return execute(request);
    }

    JSONObject getShared(String path) throws IOException, JSONException {
        return execute(apiRequest(path).get().build());
    }

    JSONObject postShared(String path, JSONObject body) throws IOException, JSONException {
        return execute(apiRequest(path).post(jsonBody(body)).build());
    }

    JSONObject patchShared(String path, JSONObject body) throws IOException, JSONException {
        return execute(apiRequest(path).patch(jsonBody(body)).build());
    }

    byte[] imageThumbnail(long fileId) throws IOException {
        if (fileId <= 0) throw new IllegalArgumentException("Invalid file ID");
        Request request = apiRequest("/files/" + fileId + "/thumbnail")
                .header("Accept", "image/jpeg").build();
        try (Response response = HTTP.newCall(request).execute()) {
            var body = response.body();
            if (response.code() != 200 || body == null || body.contentType() == null
                    || !"image".equals(body.contentType().type()) || !"jpeg".equals(body.contentType().subtype())) {
                throw new IOException("Invalid thumbnail");
            }
            int max = 1024 * 1024; // Same thumbnail budget as MediaTransfer.
            if (body.contentLength() > max || body.source().request(max + 1L)) {
                throw new IOException("Oversized thumbnail");
            }
            return body.bytes();
        }
    }

    JSONObject put(String path, JSONObject data) throws IOException, JSONException {
        Request request = apiRequest(path)
                .put(jsonBody(data))
                .build();

        return execute(request);
    }

    JSONObject delete(String path) throws IOException, JSONException {
        Request request = apiRequest(path)
                .delete()
                .build();

        return execute(request);
    }

    private static RequestBody jsonBody(JSONObject data) {
        return RequestBody.create(data.toString(), JSON);
    }

    static String normalizeKeyword(String keyword, boolean required) {
        String normalizedKeyword = keyword == null ? "" : keyword.strip();
        int length = normalizedKeyword.codePointCount(0, normalizedKeyword.length());
        if ((required || length > 0) && (length < 2 || length > 100)) {
            throw new IllegalArgumentException("Keyword must contain between 2 and 100 characters");
        }
        return normalizedKeyword;
    }

    JSONObject getConversations(String keyword, String cursor) throws IOException, JSONException {
        String normalizedKeyword = normalizeKeyword(keyword, false);
        String path = CONVERSATIONS + "?limit=" + DEFAULT_PAGE_SIZE
                + parameter("cursor", cursor);
        if (!normalizedKeyword.isEmpty()) {
            path += parameter("keyword", normalizedKeyword);
        }
        return execute(apiRequest(path).get().build());
    }

    JSONObject openDirectConversation(long userId) throws IOException, JSONException {
        if (userId <= 0) {
            throw new IllegalArgumentException("Invalid user ID");
        }

        JSONObject body = new JSONObject().put("userId", userId);
        return execute(apiRequest(CONVERSATIONS + "/direct").post(jsonBody(body)).build());
    }

    static long directConversationId(JSONObject detail, long user, long peer) throws JSONException {
        if (detail == null || !"DIRECT".equals(detail.optString("type"))
                || user <= 0 || peer <= 0 || user == peer) {
            throw new JSONException("Invalid direct conversation");
        }
        JSONArray members = detail.getJSONArray("members");
        if (members.length() != 2) throw new JSONException("Expected two members");
        String first = members.getJSONObject(0).getString("userId");
        String second = members.getJSONObject(1).getString("userId");
        String me = Long.toString(user);
        String other = Long.toString(peer);
        boolean matches = (me.equals(first) && other.equals(second))
                || (me.equals(second) && other.equals(first));
        if (!matches) {
            throw new JSONException("Unexpected direct conversation members");
        }
        // The API returns decimal strings. Avoid rounding large IDs through a double.
        long id;
        try {
            id = Long.parseLong(detail.getString("conversationId"));
        } catch (NumberFormatException invalid) {
            throw new JSONException("Invalid conversation ID");
        }
        if (id <= 0) throw new JSONException("Invalid conversation ID");
        return id;
    }

    JSONObject getConversation(long conversationId) throws IOException, JSONException {
        return execute(apiRequest(conversationPath(conversationId)).get().build());
    }

    void markRead(long conversationId, long lastReadMessageId) throws IOException, JSONException {
        if (lastReadMessageId <= 0) {
            throw new IllegalArgumentException("Invalid message ID");
        }

        JSONObject body = new JSONObject().put("lastReadMessageId", lastReadMessageId);
        put(conversationPath(conversationId) + "/read", body);
    }

    private static String conversationPath(long conversationId) {
        if (conversationId <= 0) {
            throw new IllegalArgumentException("Invalid conversation ID");
        }
        return CONVERSATIONS + "/" + conversationId;
    }

    JSONObject getMessages(long conversationId, String before, String after)
            throws IOException, JSONException {
        String path = conversationPath(conversationId) + MESSAGES
                + messagePage(before, after, DEFAULT_MESSAGE_PAGE_SIZE);
        return execute(apiRequest(path).get().build());
    }

    JSONObject sendTextMessage(long conversationId, String clientMessageId, String text,
                               Long replyToMessageId) throws IOException, JSONException {
        String path = conversationPath(conversationId) + MESSAGES;
        if (clientMessageId == null
                || !UUID.fromString(clientMessageId).toString().equalsIgnoreCase(clientMessageId)) {
            throw new IllegalArgumentException("Invalid client message ID");
        }
        if (text == null || text.isBlank() || text.length() > MAX_TEXT_LENGTH) {
            throw new IllegalArgumentException("Invalid message text");
        }
        if (replyToMessageId != null && replyToMessageId <= 0) {
            throw new IllegalArgumentException("Invalid reply message ID");
        }

        JSONObject body = new JSONObject()
                .put("clientMessageId", clientMessageId)
                .put("type", "TEXT")
                .put("text", text)
                .put("attachmentIds", new JSONArray());
        if (replyToMessageId != null) {
            body.put("replyToMessageId", replyToMessageId.longValue());
        }
        return execute(apiRequest(path).post(jsonBody(body)).build());
    }

    JSONObject searchMessages(long conversationId, String keyword, String cursor)
            throws IOException, JSONException {
        String path = conversationPath(conversationId) + MESSAGES + "/search?limit=" + DEFAULT_PAGE_SIZE
                + parameter("keyword", normalizeKeyword(keyword, true))
                + parameter("cursor", cursor);
        return execute(apiRequest(path).get().build());
    }

    JSONObject getMessage(long messageId) throws IOException, JSONException {
        return execute(apiRequest(messagePath(messageId)).get().build());
    }

    private static String messagePath(long messageId) {
        if (messageId <= 0) {
            throw new IllegalArgumentException("Invalid message ID");
        }
        return MESSAGES + "/" + messageId;
    }

    WebSocket events(WebSocketListener listener) throws IOException {
        return HTTP.newWebSocket(request("/events").build(), listener);
    }

    private RequestBody voiceBody(File file, LongConsumer bytes) {
        RequestBody audio = RequestBody.create(file, MediaType.get("audio/mp4"));
        RequestBody tracked = new RequestBody() {
            @Override public MediaType contentType() { return audio.contentType(); }
            @Override public long contentLength() throws IOException { return audio.contentLength(); }

            @Override
            public void writeTo(BufferedSink sink) throws IOException {
                var forwarding = new ForwardingSink(sink) {
                    private long written;

                    @Override
                    public void write(okio.Buffer source, long count) throws IOException {
                        super.write(source, count);
                        written += count;
                        bytes.accept(written);
                    }
                };
                BufferedSink buffer = Okio.buffer(forwarding);
                audio.writeTo(buffer);
                buffer.flush();
            }
        };
        return tracked;
    }

    String uploadVoiceFile(File file, LongConsumer bytes) throws IOException, JSONException {
        RequestBody body = new MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("kind", "VOICE")
                .addFormDataPart("file", "voice.m4a", voiceBody(file, bytes))
                .build();
        JSONObject saved = execute(apiRequest("/files").post(body).build());
        if (saved == null || !"VOICE".equals(saved.optString("kind")) || saved.isNull("fileId")) {
            throw new IOException("Invalid voice upload response");
        }
        return saved.getString("fileId");
    }

    JSONObject sendVoiceMessage(String path, String clientId, String fileId) throws IOException, JSONException {
        JSONObject body = new JSONObject().put("clientMessageId", clientId).put("type", "VOICE")
                .put("attachmentIds", new JSONArray().put(fileId));
        return execute(apiRequest(path + MESSAGES).post(jsonBody(body)).build());
    }

    Call voiceContent(String fileId) throws IOException {
        if (fileId == null || fileId.isBlank() || ".".equals(fileId) || "..".equals(fileId)) {
            throw new IOException("Missing file ID");
        }
        return HTTP.newCall(apiRequest("/files/" + Uri.encode(fileId) + "/content")
                .header("Accept", "audio/*").header("Range", "bytes=0-").build());
    }

    JSONObject upload(String path, String clientId, File file, LongConsumer bytes) throws Exception {
        RequestBody body = new MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("clientMessageId", clientId)
                .addFormDataPart("audio", "voice.m4a", voiceBody(file, bytes))
                .build();
        return execute(request(path).post(body).build());
    }

    Call audio(String path) throws IOException {
        Request request = request(path)
                .header("Accept", "audio/*")
                .build();

        return HTTP.newCall(request);
    }

    JSONObject getActiveCall() throws IOException, JSONException {
        return execute(request("/calls/active").build());
    }

    private Request.Builder request(String path) throws IOException {
        return authenticatedRequest(DIRECT_ROOT, path);
    }

    private Request.Builder apiRequest(String path) throws IOException {
        return authenticatedRequest(API_ROOT, path);
    }

    private Request.Builder authenticatedRequest(String root, String path)
            throws IOException {
        if (path == null || !path.startsWith("/") || path.startsWith("//")) {
            throw new IllegalArgumentException("Invalid API path");
        }

        String bearer = token.get();

        if (bearer == null || bearer.isBlank()) {
            throw new IOException("Missing session");
        }

        URI url = endpoint.resolve(root + path);

        return new Request.Builder()
                .url(url.toString())
                .header("Authorization", "Bearer " + bearer)
                .header("Accept", "application/json");
    }

    private JSONObject execute(Request request) throws IOException, JSONException {
        try (Response response = HTTP.newCall(request).execute()) {
            if (!response.isSuccessful()) {
                throw parseApiError(response);
            }

            if (response.code() == 204) {
                return null;
            }

            var body = response.body();

            if (body == null) {
                throw new IOException("Missing response body");
            }

            return new JSONObject(body.string());
        }
    }

    private static ApiError parseApiError(Response response) throws IOException {
        int status = response.code();
        String code = "HTTP_ERROR";
        String message = "HTTP " + status;
        var body = response.body();

        if (body != null) {
            try {
                JSONObject error = new JSONObject(body.string()).optJSONObject("error");
                if (error != null) {
                    code = error.optString("code", code);
                    message = error.optString("message", message);
                }
            } catch (JSONException ignored) {
                // Keep the HTTP status when the server returns a non-JSON error.
            }
        }
        return new ApiError(status, code, message, response.header("Retry-After"));
    }

    static String parameter(String name, String value) {
        return value == null ? "" : "&" + name + "=" + Uri.encode(value);
    }

    static String cursor(JSONObject response) {
        return readCursor(response, "nextCursor");
    }

    static String syncCursor(JSONObject response) {
        return readCursor(response, "syncCursor");
    }

    private static String readCursor(JSONObject response, String field) {
        if (response.isNull(field)) {
            return null;
        }

        String value = response.optString(field, null);

        if (value == null || value.isBlank()) {
            return null;
        }

        return value;
    }

    static String messagePage(String before, String after, int limit) {
        if (before != null && after != null) {
            throw new IllegalArgumentException(
                    "Cannot use before and after together"
            );
        }

        if (limit <= 0) {
            throw new IllegalArgumentException(
                    "Page limit must be positive"
            );
        }

        int pageSize = Math.min(limit, MAX_PAGE_SIZE);

        return "?limit=" + pageSize
                + parameter("before", before)
                + parameter("after", after);
    }

    static JSONObject object(Object... fields) throws Exception {
        JSONObject object = new JSONObject();
        for (int index = 0; index < fields.length; index += 2) {
            object.put((String) fields[index], fields[index + 1]);
        }
        return object;
    }

    static final class ApiError extends IOException {

        final int status;
        final String code;
        final String retryAfter;

        ApiError(
                int status,
                String code,
                String message,
                String retryAfter
        ) {
            super(message);
            this.status = status;
            this.code = code;
            this.retryAfter = retryAfter;
        }
    }
}
