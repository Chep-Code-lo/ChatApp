package com.example.chatapp.core.push;

import static org.junit.Assert.*;

import com.example.chatapp.core.storage.AuthSessionManager;
import com.example.chatapp.core.storage.AuthTestSessions;
import java.io.IOException;
import java.util.UUID;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;

public class PushApiTest {
    private static final UUID DEVICE = UUID.fromString("dafb90ba-a3c2-4024-988d-750c3009f047");
    private static final String EXPIRED = "{\"error\":{\"code\":\"TOKEN_EXPIRED\"}}";
    private final AuthSessionManager sessions = AuthTestSessions.memory();
    private AuthSessionManager.Handle owner;
    private int requests, refreshes;

    @Before public void login() throws IOException {
        owner = sessions.login(sessions.beginLogin(), 7, "first", "first-refresh");
    }

    private PushApi api(Interceptor fixture) {
        OkHttpClient client = new OkHttpClient.Builder()
                .dns(host -> { throw new AssertionError("No external requests allowed"); })
                .addInterceptor(chain -> {
                    requests++;
                    Request request = chain.request();
                    assertEquals("https", request.url().scheme());
                    assertEquals("api.hackerlo.online", request.url().host());
                    assertNull(request.url().query());
                    assertEquals("no-store", request.header("Cache-Control"));
                    assertEquals("Bearer " + owner.get(), request.header("Authorization"));
                    return fixture.intercept(chain);
                }).build();
        return new PushApi(sessions, client, (manager, handle, rejected) -> {
            refreshes++;
            assertSame(sessions, manager);
            assertSame(owner, handle);
            assertEquals("first", rejected);
            return manager.rotate(handle, "first-refresh", "next", "next-refresh");
        });
    }

    private static Response reply(Interceptor.Chain chain, int status, String json) {
        return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .message("fixture").code(status).body(ResponseBody.create(json, null)).build();
    }

    @Test public void registrationUsesStableUuidExactJsonAndEmpty204() throws Exception {
        String token = "a".repeat(510) + ":~";
        PushApi api = api(chain -> {
            Request request = chain.request();
            assertEquals("PUT", request.method());
            assertEquals("/api/v1/users/me/devices/" + DEVICE, request.url().encodedPath());
            assertEquals("application/json; charset=utf-8", request.body().contentType().toString());
            Buffer buffer = new Buffer();
            request.body().writeTo(buffer);
            try {
                JSONObject data = new JSONObject(buffer.readUtf8());
                assertEquals(2, data.length());
                assertEquals("ANDROID", data.getString("platform"));
                assertEquals(token, data.getString("fcmToken"));
            } catch (JSONException e) {
                throw new AssertionError(e);
            }
            return requests == 1 ? reply(chain, 401, EXPIRED) : reply(chain, 204, "");
        });
        api.register(owner, DEVICE, token);
        assertEquals(2, requests);
        assertEquals(1, refreshes);
        assertEquals("next", owner.get());
    }

    @Test public void rejectsInvalidInputBeforeNetwork() {
        PushApi api = api(chain -> { throw new AssertionError("Invalid input"); });
        for (String token : new String[]{null, "", "a b", "a\n", "á", "a".repeat(513)}) {
            assertThrows(IOException.class, () -> api.register(owner, DEVICE, token));
        }
        assertThrows(IOException.class, () -> api.register(owner, null, "x"));
        assertThrows(IOException.class, () -> api.call(owner, 0));
        assertThrows(IOException.class, () -> api.message(owner, -1));
        assertThrows(IOException.class, () -> api.call(null, 1));
        assertEquals(0, requests);
    }

    @Test public void callAndMessageReadOnlyUseV23WithExactStringIds() throws Exception {
        PushApi api = api(chain -> {
            assertEquals("GET", chain.request().method());
            assertNull(chain.request().body());
            String path = chain.request().url().encodedPath();
            if (requests == 1) {
                assertEquals("/api/v1/calls/9007199254740993", path);
                return reply(chain, 200, "{\"callId\":\"9007199254740993\",\"status\":\"RINGING\"}");
            }
            assertEquals("/api/v1/messages/8", path);
            return reply(chain, 200, "{\"messageId\":\"8\",\"conversationId\":\"9\"}");
        });
        assertEquals("RINGING", api.call(owner, 9007199254740993L).getString("status"));
        assertEquals("9", api.message(owner, 8).getString("conversationId"));
        assertEquals(2, requests);
        assertEquals(0, refreshes);
    }

    @Test public void staleOrOversizedDetailsCannotBeUsed() {
        PushApi api = api(chain -> reply(chain, 200, "{\"callId\":8,\"messageId\":\"7\"}"));
        assertThrows(IOException.class, () -> api.call(owner, 8));
        assertThrows(IOException.class, () -> api.message(owner, 8));
        PushApi large = api(chain -> reply(chain, 200, "{\"messageId\":\"8\"}" + " ".repeat(65536)));
        assertThrows(IOException.class, () -> large.message(owner, 8));
        PushApi malformed = api(chain -> reply(chain, 200, "{"));
        assertThrows(JSONException.class, () -> malformed.call(owner, 8));
    }

    @Test public void otherFailuresNeverRefreshAndRegistrationRequires204() {
        for (int status : new int[]{200, 401, 403, 429, 503}) {
            PushApi api = api(chain -> reply(chain, status, status == 401
                    ? "{\"error\":{\"code\":\"UNAUTHORIZED\"}}" : EXPIRED));
            assertThrows(IOException.class, () -> api.register(owner, DEVICE, "x"));
        }
        assertEquals(5, requests);
        assertEquals(0, refreshes);
    }

    @Test public void repeatedExpiryStopsAfterOneRenewal() {
        PushApi api = api(chain -> reply(chain, 401, EXPIRED));
        assertThrows(IOException.class, () -> api.call(owner, 8));
        assertEquals(2, requests);
        assertEquals(1, refreshes);
    }

    @Test public void lateSuccessAndSubsequentRequestsCannotCrossLogins() {
        PushApi api = api(chain -> {
            sessions.login(sessions.beginLogin(), owner.accountId, "replacement", "replacement-refresh");
            return reply(chain, 200, "{\"messageId\":\"8\"}");
        });
        assertThrows(IOException.class, () -> api.message(owner, 8));
        assertThrows(IOException.class, () -> api.register(owner, DEVICE, "x"));
        assertEquals(1, requests);
        assertEquals("replacement", sessions.currentHandle().get());
    }

    @Test public void expiryAfterLogoutCannotRefreshTheOldSession() {
        PushApi api = api(chain -> {
            sessions.clear(owner);
            return reply(chain, 401, EXPIRED);
        });
        assertThrows(IOException.class, () -> api.message(owner, 8));
        assertEquals(1, requests);
        assertEquals(0, refreshes);
    }
}
