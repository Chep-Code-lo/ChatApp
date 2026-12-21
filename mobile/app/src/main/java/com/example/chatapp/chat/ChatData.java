package com.example.chatapp.chat;

import android.net.Uri;
import com.example.chatapp.core.utils.FriendPhone;
import com.example.chatapp.media.MediaFileSource;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.Supplier;
import okhttp3.Call;
import okhttp3.HttpUrl;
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

    private static final MediaType JSON = MediaType.get("application/json");
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .followRedirects(false)
            .pingInterval(20, TimeUnit.SECONDS)
            .callTimeout(15, TimeUnit.SECONDS)
            .build();

    private final URI endpoint;
    private final Supplier<String> token;
    private final Call.Factory jsonCalls;
    private final Call.Factory assistantCalls;
    private final WebSocket.Factory sockets;

    ChatData(URI endpoint, Supplier<String> token) {
        this(endpoint, token, HTTP);
    }

    ChatData(URI endpoint, Supplier<String> token, Call.Factory jsonCalls) {
        this(endpoint, token, jsonCalls, HTTP);
    }

    ChatData(URI endpoint, Supplier<String> token, Call.Factory jsonCalls, WebSocket.Factory sockets) {
        if (!"https".equalsIgnoreCase(endpoint.getScheme()) || endpoint.getHost() == null
                || endpoint.getUserInfo() != null || endpoint.getQuery() != null || endpoint.getFragment() != null) {
            throw new IllegalArgumentException("Chat requires an HTTPS backend URL");
        }
        this.endpoint = endpoint;
        this.token = token;
        this.jsonCalls = jsonCalls;
        // Share the authenticated transport, interceptors and connection pool. AI has a longer deadline.
        this.assistantCalls = jsonCalls instanceof OkHttpClient ? ((OkHttpClient) jsonCalls).newBuilder()
                .retryOnConnectionFailure(false).readTimeout(36, TimeUnit.SECONDS)
                .callTimeout(40, TimeUnit.SECONDS).build() : jsonCalls;
        this.sockets = sockets;
    }

    MediaFileSource mediaFiles(long accountId, BooleanSupplier active) {
        OkHttpClient client = jsonCalls instanceof OkHttpClient ? (OkHttpClient) jsonCalls : HTTP;
        if (client.followRedirects()) client = client.newBuilder().followRedirects(false).build();
        return new MediaFileSource(accountId, endpoint, client, this::apiRequest, active);
    }

    JSONObject get(String path) throws IOException, JSONException {
        Request request = request(path)
                .get()
                .build();

        return execute(request);
    }

    JSONObject callDetail(long id) throws IOException, JSONException {
        if (id <= 0) throw new IOException("Invalid call ID");
        JSONObject detail = getShared("/calls/" + id);
        if (ChatData.id(detail, "callId") != id) throw new IOException("Unexpected call ID");
        return detail;
    }

    JSONObject startCall(long callee, String clientId) throws IOException, JSONException {
        JSONObject result = postShared("/calls", new JSONObject()
                .put("calleeId", Long.toString(callee)).put("clientCallId", clientId));
        // Start returns only callId/status. Resolve participants and the current state on replay.
        JSONObject detail = callDetail(ChatData.id(result, "callId"));
        if (ChatData.id(detail, "calleeId") != callee) throw new IOException("Unexpected callee");
        return detail;
    }

    JSONObject changeCall(long id, String action) throws IOException, JSONException {
        if (id <= 0 || !List.of("accept", "reject", "cancel", "end").contains(action)) {
            throw new IOException("Invalid call action");
        }
        return execute(apiRequest("/calls/" + id + "/" + action)
                .post(RequestBody.create(new byte[0], null)).build());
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
        return imageThumbnail(Long.toString(fileId));
    }

    byte[] imageThumbnail(String fileId) throws IOException {
        if (!VoiceSendState.validFileId(fileId)) throw new IllegalArgumentException("Invalid file ID");
        Request request = apiRequest("/files/" + fileId + "/thumbnail")
                .header("Accept", "image/jpeg").build();
        try (Response response = jsonCalls.newCall(request).execute()) {
            if (response.code() == 404) throw new ApiError(404, "NOT_FOUND", "Thumbnail unavailable", null);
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
        return getConversations(keyword, cursor, null);
    }

    JSONObject getConversations(String keyword, String cursor, Consumer<Call> register)
            throws IOException, JSONException {
        return searchPage(CONVERSATIONS, normalizeKeyword(keyword, false), cursor, register);
    }

    JSONObject searchUsers(String keyword, String cursor, Consumer<Call> register)
            throws IOException, JSONException {
        String phone = normalizeKeyword(keyword, true);
        if (!FriendPhone.isComplete(phone)) throw new IllegalArgumentException("Phone number required");
        return searchPage("/users/search", phone, cursor, register);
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

    static boolean isTimelineMessage(JSONObject data) {
        return id(data, "messageId") > 0 && id(data, "conversationId") > 0
                && id(data.optJSONObject("sender"), "userId") > 0
                && !data.isNull("type") && data.optJSONArray("attachments") != null;
    }

    // Android JSONObject.optLong can round decimal strings above 2^53.
    static long id(JSONObject object, String field) {
        if (object == null || object.isNull(field)) return 0;
        try {
            long value = Long.parseLong(object.optString(field));
            return Math.max(0, value);
        } catch (NumberFormatException invalid) {
            return 0;
        }
    }

    void markRead(long conversationId, long lastReadMessageId) throws IOException, JSONException {
        if (lastReadMessageId <= 0) {
            throw new IllegalArgumentException("Invalid message ID");
        }

        JSONObject body = new JSONObject().put("lastReadMessageId", lastReadMessageId);
        if (put(conversationPath(conversationId) + "/read", body) != null) {
            throw new IOException("Expected HTTP 204 for read receipt");
        }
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

    private static JSONObject messageBody(String clientMessageId, String type) throws JSONException {
        return new JSONObject().put("clientMessageId", clientId(clientMessageId)).put("type", type);
    }

    private static String clientId(String id) {
        if (id == null || !UUID.fromString(id).toString().equalsIgnoreCase(id)) {
            throw new IllegalArgumentException("Invalid client ID");
        }
        return id;
    }

    JSONObject sendTextMessage(long conversationId, String clientMessageId, String text,
                               Long replyToMessageId) throws IOException, JSONException {
        if (!ChatOutbox.validText(text)) {
            throw new IllegalArgumentException("Invalid message text");
        }
        if (replyToMessageId != null && replyToMessageId <= 0) {
            throw new IllegalArgumentException("Invalid reply message ID");
        }

        JSONObject body = messageBody(clientMessageId, "TEXT")
                .put("text", text)
                .put("attachmentIds", new JSONArray());
        if (replyToMessageId != null) {
            body.put("replyToMessageId", replyToMessageId.longValue());
        }
        return postMessage(conversationId, body);
    }

    JSONObject sendAttachmentMessage(long conversationId, String clientMessageId, ChatAttachment file)
            throws IOException, JSONException {
        JSONObject body = messageBody(clientMessageId, file.type)
                .put("attachmentIds", new JSONArray().put(file.fileId));
        return postMessage(conversationId, body);
    }

    private JSONObject postMessage(long conversationId, JSONObject body) throws IOException, JSONException {
        return postWithReceipt(conversationPath(conversationId) + MESSAGES, body);
    }

    JSONObject forward(long messageId, String clientRequestId, List<String> conversationIds)
            throws IOException, JSONException {
        if (conversationIds == null || conversationIds.isEmpty() || conversationIds.size() > 5
                || conversationIds.stream().distinct().count() != conversationIds.size()) {
            throw new IllegalArgumentException("Expected 1 to 5 unique conversations");
        }
        for (String id : conversationIds) {
            long value = Long.parseLong(id);
            if (value <= 0 || !Long.toString(value).equals(id)) {
                throw new IllegalArgumentException("Invalid conversation ID");
            }
        }
        JSONObject body = new JSONObject().put("clientRequestId", clientId(clientRequestId))
                .put("conversationIds", new JSONArray(conversationIds));
        return postWithReceipt(messagePath(messageId) + "/forwards", body);
    }

    private JSONObject postWithReceipt(String path, JSONObject body) throws IOException, JSONException {
        Request request = apiRequest(path).post(jsonBody(body)).build();
        try (Response response = jsonCalls.newCall(request).execute()) {
            if (!response.isSuccessful()) throw parseApiError(response);
            if (response.code() != 201 && response.code() != 200) {
                throw new IOException("Unexpected message status " + response.code());
            }
            var receipt = response.body();
            if (receipt == null) throw new IOException("Missing message receipt");
            return new JSONObject(receipt.string());
        }
    }

    JSONObject searchMessages(long conversationId, String keyword, String cursor)
            throws IOException, JSONException {
        return searchMessages(conversationId, keyword, cursor, null);
    }

    JSONObject searchMessages(long conversationId, String keyword, String cursor, Consumer<Call> register)
            throws IOException, JSONException {
        return searchPage(conversationPath(conversationId) + MESSAGES + "/search",
                normalizeKeyword(keyword, true), cursor, register);
    }

    private JSONObject searchPage(String path, String keyword, String cursor, Consumer<Call> register)
            throws IOException, JSONException {
        if (cursor != null && cursor.isBlank()) throw new IllegalArgumentException("Empty search cursor");
        Request request = apiRequest(path).get().build();
        // Pass raw values to OkHttp. A literal plus or percent belongs to the opaque cursor.
        HttpUrl.Builder url = request.url().newBuilder()
                .addQueryParameter("limit", Integer.toString(DEFAULT_PAGE_SIZE));
        if (!keyword.isEmpty()) url.addQueryParameter("keyword", keyword);
        if (cursor != null) url.addQueryParameter("cursor", cursor);
        return execute(request.newBuilder().url(url.build()).build(), register);
    }

    JSONObject getMessage(long messageId) throws IOException, JSONException {
        return execute(apiRequest(messagePath(messageId)).get().build());
    }

    JSONObject getReactions(long messageId, String cursor) throws IOException, JSONException {
        return searchPage(messagePath(messageId) + "/reactions", "", cursor, null);
    }

    void changeReaction(long messageId, String emoji) throws IOException, JSONException {
        String path = messagePath(messageId) + "/reactions/me";
        if (emoji != null && emoji.isBlank()) throw new IllegalArgumentException("Empty reaction");
        JSONObject result = emoji == null ? delete(path) : put(path, new JSONObject().put("emoji", emoji));
        if (result != null) throw new IOException("Expected HTTP 204 for reaction");
    }

    private static String messagePath(long messageId) {
        if (messageId <= 0) {
            throw new IllegalArgumentException("Invalid message ID");
        }
        return MESSAGES + "/" + messageId;
    }

    String accessToken() {
        return token.get();
    }

    WebSocket events(String accessToken, WebSocketListener listener) throws IOException {
        // OkHttp upgrades the HTTPS request to WSS at the origin, outside both REST roots.
        Request request = authenticatedRequest("", "/ws", accessToken).build();
        return sockets.newWebSocket(request, listener);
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
        return jsonCalls.newCall(apiRequest("/files/" + Uri.encode(fileId) + "/content")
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

        return jsonCalls.newCall(request);
    }

    Call iceServers() throws IOException {
        // ICE is a shared WebRTC endpoint, outside /direct-chat and /calls.
        return jsonCalls.newCall(apiRequest("/webrtc/ice-servers")
                .header("Cache-Control", "no-cache, no-store").get().build());
    }

    private Request.Builder request(String path) throws IOException {
        return authenticatedRequest(DIRECT_ROOT, path);
    }

    private Request.Builder apiRequest(String path) throws IOException {
        return authenticatedRequest(API_ROOT, path);
    }

    private Request.Builder authenticatedRequest(String root, String path)
            throws IOException {
        return authenticatedRequest(root, path, token.get());
    }

    private Request.Builder authenticatedRequest(String root, String path, String bearer)
            throws IOException {
        if (path == null || !path.startsWith("/") || path.startsWith("//")) {
            throw new IllegalArgumentException("Invalid API path");
        }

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
        return execute(request, null);
    }

    private JSONObject execute(Request request, Consumer<Call> register) throws IOException, JSONException {
        return execute(request, register, jsonCalls);
    }

    JSONObject assistant(String path, String method, JSONObject body, Consumer<Call> register)
            throws IOException, JSONException {
        Request request = apiRequest(path).method(method, body == null ? null : jsonBody(body)).build();
        return execute(request, register, assistantCalls);
    }

    private JSONObject execute(Request request, Consumer<Call> register, Call.Factory calls)
            throws IOException, JSONException {
        Call call = calls.newCall(request);
        if (register != null) register.accept(call);
        try (Response response = call.execute()) {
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

        String query = "?limit=" + pageSize;
        String cursor = before != null ? before : after;
        if (cursor == null) return query;
        if (cursor.isBlank()) throw new IllegalArgumentException("Empty history cursor");
        return query + (before != null ? "&before=" : "&after=")
                + URLEncoder.encode(cursor, StandardCharsets.UTF_8);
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
