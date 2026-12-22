package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class VoiceSendContractTest {
    private static final String ROOM = "/conversations/17";
    private static final String FILES = "/api/v1/files";
    private static final String MESSAGES = "/api/v1" + ROOM + "/messages";
    private static final String FILE_ID = "9007199254740993";
    private static final String VOICE = "{\"kind\":\"VOICE\",\"fileId\":\"" + FILE_ID + "\"}";
    private final VoiceSendState state = new VoiceSendState();
    private final List<String> paths = new ArrayList<>();
    private final List<String> bodies = new ArrayList<>();
    private File audio;
    private boolean active = true;

    @Before public void setUp() throws IOException {
        File cache = InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir();
        audio = File.createTempFile("voice-test-", ".m4a", cache);
        Files.write(audio.toPath(), "fixture-audio".getBytes(StandardCharsets.UTF_8));
    }

    @After public void cleanup() throws IOException {
        if (audio != null) Files.deleteIfExists(audio.toPath());
    }

    @Test public void retryReusesUploadedFileAndClientMessageId() throws Exception {
        String saved = sharedAck().toString();
        ChatData data = offline(chain -> {
            Request request = chain.request();
            if (FILES.equals(request.url().encodedPath())) return reply(request, 201, VOICE);
            return paths.size() == 2 ? reply(request, 503, "{}") : reply(request, 200, saved);
        });

        assertEquals(503, assertThrows(ChatData.ApiError.class, () -> send(data, true)).status);
        assertEquals("61", send(data, true).getString("messageId"));
        assertEquals(List.of(FILES, MESSAGES, MESSAGES), paths);
        assertTrue(bodies.get(0).contains("name=\"kind\""));
        assertTrue(bodies.get(0).contains("\r\n\r\nVOICE\r\n"));
        assertTrue(bodies.get(0).contains("name=\"file\""));
        for (String body : bodies.subList(1, 3)) {
            JSONObject message = new JSONObject(body);
            assertEquals(state.clientId, message.getString("clientMessageId"));
            assertEquals("VOICE", message.getString("type"));
            assertFalse(message.has("text"));
            JSONArray ids = message.getJSONArray("attachmentIds");
            assertEquals(1, ids.length());
            assertEquals(FILE_ID, ids.get(0));
        }
    }

    @Test public void confirmedMissingUploadCanBeReplacedWithoutChangingClientId() throws Exception {
        String saved = sharedAck().toString();
        ChatData data = offline(chain -> {
            Request request = chain.request();
            if (FILES.equals(request.url().encodedPath())) return reply(request, 201, VOICE);
            return paths.size() == 2
                    ? reply(request, 404, "{\"error\":{\"code\":\"VOICE_UPLOAD_MISSING\"}}")
                    : reply(request, 200, saved);
        });
        assertEquals(404, assertThrows(ChatData.ApiError.class, () -> send(data, true)).status);
        assertEquals("61", send(data, true).getString("messageId"));
        assertEquals(List.of(FILES, MESSAGES, FILES, MESSAGES), paths);
        assertEquals(new JSONObject(bodies.get(1)).getString("clientMessageId"),
                new JSONObject(bodies.get(3)).getString("clientMessageId"));
    }

    @Test public void sessionChangeDuringUploadStopsBeforeMessagePost() {
        ChatData data = offline(chain -> {
            active = false;
            return reply(chain.request(), 201, VOICE);
        });
        assertThrows(IOException.class, () -> send(data, true));
        assertEquals(List.of(FILES), paths);
    }

    @Test public void rejectsWrongSenderOrAttachment() throws Exception {
        JSONObject wrongSender = sharedAck();
        wrongSender.getJSONObject("sender").put("userId", "3");
        JSONObject wrongFile = sharedAck();
        wrongFile.getJSONArray("attachments").getJSONObject(0).put("fileId", "42");
        JSONObject wrongKind = sharedAck();
        wrongKind.getJSONArray("attachments").getJSONObject(0).put("kind", "FILE");
        JSONObject extra = sharedAck();
        extra.getJSONArray("attachments").put(new JSONObject(VOICE));
        for (JSONObject saved : List.of(wrongSender, wrongFile, wrongKind, extra)) {
            ChatData data = offline(chain -> FILES.equals(chain.request().url().encodedPath())
                    ? reply(chain.request(), 201, VOICE) : reply(chain.request(), 201, saved.toString()));
            assertThrows(IOException.class, () -> send(data, true));
        }
        assertEquals(List.of(FILES, MESSAGES, MESSAGES, MESSAGES, MESSAGES), paths);
    }

    @Test public void directRetryUsesOriginalMultipartAudioAndUuid() throws Exception {
        String saved = new JSONObject().put("messageId", 61).put("conversationId", 17)
                .put("sender", new JSONObject().put("userId", 2)).put("clientMessageId", state.clientId)
                .put("type", "VOICE").put("voice", new JSONObject().put("attachmentId", 41)).toString();
        ChatData data = offline(chain -> paths.size() == 1
                ? reply(chain.request(), 503, "{}") : reply(chain.request(), 200, saved));
        assertThrows(ChatData.ApiError.class, () -> send(data, false));
        assertEquals(61, send(data, false).getLong("messageId"));
        String direct = "/api/v1/direct-chat" + ROOM + "/voice";
        assertEquals(List.of(direct, direct), paths);
        for (String body : bodies) {
            assertTrue(body.contains("name=\"clientMessageId\""));
            assertTrue(body.contains("\r\n\r\n" + state.clientId + "\r\n"));
            assertTrue(body.contains("name=\"audio\""));
            assertTrue(body.contains("\r\n\r\nfixture-audio\r\n"));
        }
    }

    private JSONObject sharedAck() throws JSONException {
        return new JSONObject().put("messageId", "61").put("conversationId", "17")
                .put("sender", new JSONObject().put("userId", "2")).put("clientMessageId", state.clientId)
                .put("type", "VOICE").put("attachments", new JSONArray().put(new JSONObject(VOICE)));
    }

    private JSONObject send(ChatData data, boolean shared) throws Exception {
        return state.send(data, 2, ROOM, shared, audio, bytes -> {}, () -> active);
    }

    private ChatData offline(Interceptor handler) {
        OkHttpClient client = new OkHttpClient.Builder().followRedirects(false)
                .dns(host -> { throw new AssertionError("Unexpected network call"); })
                .addInterceptor(chain -> {
                    Request request = chain.request();
                    assertEquals("POST", request.method());
                    assertEquals("example.invalid", request.url().host());
                    assertEquals("Bearer fixture", request.header("Authorization"));
                    paths.add(request.url().encodedPath());
                    Buffer buffer = new Buffer();
                    request.body().writeTo(buffer);
                    bodies.add(buffer.readUtf8());
                    return handler.intercept(chain);
                }).build();
        return new ChatData(URI.create("https://example.invalid"), () -> "fixture", client);
    }

    private static Response reply(Request request, int code, String body) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body(ResponseBody.create(body, null)).build();
    }
}
