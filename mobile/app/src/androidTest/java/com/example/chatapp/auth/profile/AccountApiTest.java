package com.example.chatapp.auth.profile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

public class AccountApiTest {
    @Test public void coverUsesSeparateEndpointAndPreservesFileId() throws Exception {
        java.util.List<String> requests = new java.util.ArrayList<>();
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            Request request = chain.request();
            Buffer buffer = new Buffer();
            if (request.body() != null) request.body().writeTo(buffer);
            requests.add(request.method() + " " + request.url().encodedPath() + " " + buffer.readUtf8());
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(204).message("fixture").body(ResponseBody.create("", null)).build();
        }).build();
        AccountApi api = new AccountApi(() -> "fixture", offline);
        api.cover("9007199254740993");
        api.cover(null);
        assertEquals(java.util.List.of("PUT /api/v1/users/me/cover {\"fileId\":\"9007199254740993\"}",
                "DELETE /api/v1/users/me/cover "), requests);
    }

    @Test public void restoreRenewsOnceAndChecksAccountBeforeOpeningChat() throws Exception {
        for (int lastStatus : new int[]{200, 401, 403}) {
            var sessions = com.example.chatapp.core.storage.AuthTestSessions.memory();
            var handle = sessions.login(sessions.beginLogin(), 5, "old", "previous");
            int[] count = {0, 0};
            OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
                int index = count[0]++;
                assertEquals("/api/v1/users/me", chain.request().url().encodedPath());
                assertEquals(index == 0 ? "Bearer old" : "Bearer rotated", chain.request().header("Authorization"));
                return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                        .code(index == 0 ? 401 : lastStatus).message("fixture")
                        .body(ResponseBody.create("{\"userId\":\"5\"}", null)).build();
            }).build();
            AccountApi restoring = new AccountApi(handle, offline, rejected -> {
                count[1]++;
                assertEquals("old", rejected);
                try { return sessions.rotate(handle, "previous", "rotated", "next"); }
                catch (IOException e) { throw new AssertionError(e); }
            });
            assertEquals(lastStatus == 200, restoring.verify());
            assertArrayEquals(new int[]{2, 1}, count);
        }
    }

    @Test public void writesRenewOnceAndReplayTheSameBody() throws Exception {
        var sessions = com.example.chatapp.core.storage.AuthTestSessions.memory();
        var handle = sessions.login(sessions.beginLogin(), 5, "old", "previous");
        java.util.List<String> seen = new java.util.ArrayList<>();
        int[] renewals = {0};
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            Request request = chain.request();
            Buffer buffer = new Buffer();
            if (request.body() != null) request.body().writeTo(buffer);
            seen.add(request.method() + " " + request.header("Authorization") + " " + buffer.readUtf8());
            boolean first = seen.size() == 1;
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                    .code(first ? 401 : 200).message("fixture")
                    .body(ResponseBody.create(first ? "{}"
                            : "{\"theme\":\"DARK\",\"appLanguage\":\"vi\",\"translationLanguage\":\"en\"}", null))
                    .build();
        }).build();
        AccountApi write = new AccountApi(handle, offline, rejected -> {
            renewals[0]++;
            assertEquals("old", rejected);
            try { return sessions.rotate(handle, "previous", "rotated", "next"); }
            catch (IOException e) { throw new AssertionError(e); }
        });
        assertEquals("DARK", write.settings("DARK", null, null).getString("theme"));
        assertEquals(1, renewals[0]);
        assertEquals(java.util.List.of("PATCH Bearer old {\"theme\":\"DARK\"}",
                "PATCH Bearer rotated {\"theme\":\"DARK\"}"), seen);
    }

    @Test public void streamedUploadRenewsButLeavesTheReplayToTheCaller() throws Exception {
        var sessions = com.example.chatapp.core.storage.AuthTestSessions.memory();
        var handle = sessions.login(sessions.beginLogin(), 5, "old", "previous");
        int[] count = {0};
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            count[0]++;
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(401).message("fixture").body(ResponseBody.create("{}", null)).build();
        }).build();
        AccountApi write = new AccountApi(handle, offline, rejected -> {
            try { return sessions.rotate(handle, "previous", "rotated", "next"); }
            catch (IOException e) { throw new AssertionError(e); }
        });
        AccountApi.Failure failure = assertThrows(AccountApi.Failure.class,
                () -> write.upload(new ByteArrayInputStream(new byte[3]), "image/png", n -> {}));
        assertTrue(failure.renewed);
        assertEquals(401, failure.status);
        assertEquals(1, count[0]);
        assertEquals("rotated", handle.get());
    }

    @Test public void languageTagsRoundTripWithoutLosingScript() throws Exception {
        status = 200;
        String[] tags = {"vi","en","ja","ko","zh-Hans","zh-Hant","fr","de","th","es"};
        for (int i = 0; i < tags.length; i++) {
            String app = tags[i], translation = tags[(i + 1) % tags.length];
            reply = new JSONObject().put("theme", "SYSTEM").put("appLanguage", app)
                    .put("translationLanguage", translation).toString();
            JSONObject accepted = api.settings("SYSTEM", app, translation);
            assertEquals(app, accepted.getString("appLanguage"));
            assertEquals(translation, accepted.getString("translationLanguage"));
            assertEquals(app, new JSONObject(body).getString("appLanguage"));
            assertEquals(translation, new JSONObject(body).getString("translationLanguage"));
        }
    }
    private final AtomicReference<String> token = new AtomicReference<>("fixture");
    private String method, path, body;
    private int status, calls;
    private String reply = "";
    private final AccountApi api = new AccountApi(token::get, new OkHttpClient.Builder()
            .addInterceptor(chain -> {
                Request request = chain.request();
                assertEquals("https", request.url().scheme());
                assertEquals("api.hackerlo.online", request.url().host());
                assertEquals("Bearer " + token.get(), request.header("Authorization"));
                method = request.method();
                path = request.url().encodedPath();
                calls++;
                Buffer buffer = new Buffer();
                if (request.body() != null) request.body().writeTo(buffer);
                body = buffer.readUtf8();
                return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                        .code(status).message("fixture").header("Retry-After", "45")
                        .body(ResponseBody.create(reply, null)).build();
            }).build());

    @Test public void profileCanClearBioWithoutChangingContact() throws Exception {
        status = 200;
        reply = "{\"userId\":\"5\",\"displayName\":\"Demo\"}";
        api.update(5, "Demo", "");
        assertEquals("/api/v1/users/me", path);
        assertEquals("PATCH", method);
        JSONObject patch = new JSONObject(body);
        assertEquals(2, patch.length());
        assertTrue(patch.has("bio") && patch.isNull("bio"));
        assertThrows(IOException.class, () -> api.update(6, "Demo", ""));
    }

    @Test public void themeSwitchDoesNotOverwriteLanguages() throws Exception {
        status = 200;
        reply = "{\"theme\":\"DARK\",\"appLanguage\":\"vi\",\"translationLanguage\":\"en\"}";
        api.settings();
        assertEquals("GET", method);
        token.set("rotated");
        api.settings("DARK", null, null);
        assertEquals("PATCH", method);
        assertEquals("/api/v1/users/me/settings", path);
        assertEquals(1, new JSONObject(body).length());
        api.settings("SYSTEM", "en", "vi");
        assertEquals("vi", new JSONObject(body).getString("translationLanguage"));
        assertEquals("en", new JSONObject(body).getString("appLanguage"));
    }

    @Test public void passwordIsPutAndNotRetried() throws Exception {
        status = 400;
        reply = "{\"error\":{\"code\":\"INVALID_CURRENT_PASSWORD\"}}";
        AccountApi.Failure error = assertThrows(AccountApi.Failure.class,
                () -> api.password(" old ", "new"));
        assertEquals("INVALID_CURRENT_PASSWORD", error.code);
        assertEquals("PUT", method);
        assertEquals("/api/v1/users/me/password", path);
        assertEquals(" old ", new JSONObject(body).getString("currentPassword"));
        assertEquals("new", new JSONObject(body).getString("newPassword"));
        assertEquals(1, calls);
        status = 429;
        assertEquals(45, assertThrows(AccountApi.Failure.class, () -> api.password("a", "b")).retry);
        status = 204;
        reply = "";
        api.password("a", "b");
    }

    @Test public void uploadReceiptThenAttachAndRemove() throws Exception {
        status = 201;
        reply = "{\"fileId\":\"42\",\"sizeBytes\":3,\"kind\":\"IMAGE\"}";
        String id = api.upload(new ByteArrayInputStream(new byte[3]), "image/png", n -> {});
        assertEquals("/api/v1/files", path);
        assertEquals("POST", method);
        assertTrue(body.contains("name=\"kind\"") && body.contains("IMAGE") && body.contains("name=\"file\""));
        assertEquals("42", id);
        status = 204;
        reply = "";
        api.avatar(id);
        assertEquals("PUT", method);
        assertEquals("/api/v1/users/me/avatar", path);
        assertEquals(id, new JSONObject(body).getString("fileId"));
        api.avatar(null);
        assertEquals("DELETE", method);
        assertEquals("", body);
    }

    @Test public void invalidUploadNeverAttachesFile() {
        status = 201;
        reply = "{\"fileId\":\"42\",\"sizeBytes\":1,\"kind\":\"IMAGE\"}";
        assertThrows(IOException.class, () -> api.upload(new ByteArrayInputStream(new byte[3]), "image/png", n -> {}));
        assertThrows(IOException.class, () -> api.upload(new ByteArrayInputStream(new byte[3]), "video/mp4", n -> {}));
        assertEquals(1, calls);
    }

    @Test public void expiredSessionStopsBeforeNetwork() {
        token.set(null);
        assertThrows(IOException.class, api::settings);
        assertEquals(0, calls);
    }
}
