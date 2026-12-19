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
