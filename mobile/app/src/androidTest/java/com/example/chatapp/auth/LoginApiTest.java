package com.example.chatapp.auth;

import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

import java.io.IOException;
import java.net.SocketTimeoutException;
import javax.net.ssl.SSLException;

public class LoginApiTest {
    private static final String SUCCESS = "{\"accessToken\":\"mock-a\",\"refreshToken\":\"mock-r\","
            + "\"user\":{\"userId\":\"42\",\"displayName\":\"Demo\",\"avatarFileId\":null}}";

    @Test public void loginPayloadPreservesPassword() throws Exception {
        assertEquals("https://api.hackerlo.online/api/v1/auth/login", LoginApi.URL);
        JSONObject body = new JSONObject(LoginApi.request(" 0901234567 ", " a \"b\" "));
        assertEquals(2, body.length());
        assertEquals("0901234567", body.getString("phoneNumber"));
        assertEquals(" a \"b\" ", body.getString("password"));
    }

    @Test public void mapsProfileAndBothTokens() {
        LoginApi.Session session = LoginApi.parse(200, SUCCESS, null).session;
        assertEquals(42L, session.accountId);
        assertEquals("Demo", session.displayName);
        assertNull(session.avatarFileId);
        assertEquals("mock-a", session.accessToken);
        assertEquals("mock-r", session.refreshToken);
        assertFalse(session.toString().contains("mock-"));
    }

    @Test public void rejectsIncompleteOrInvalidResponse() {
        for (String body : new String[]{null, "", "<html>", "{}", SUCCESS.replace("mock-r", ""),
                SUCCESS.replace("42", "0"), SUCCESS.replace("42", "9223372036854775808"),
                SUCCESS.replace("\"42\"", "42"), SUCCESS.replace("\"mock-a\"", "null"),
                SUCCESS.replace("mock-a", "a b"), SUCCESS.replace("mock-r", "r\\n")}) {
            assertEquals(LoginApi.Error.MALFORMED, LoginApi.parse(200, body, null).error);
        }
    }

    private LoginApi.Error error(int http, String code) {
        return LoginApi.parse(http, "{\"error\":{\"code\":\"" + code + "\"}}", null).error;
    }

    @Test public void distinguishesCredentialsAndRegistration() {
        assertEquals(LoginApi.Error.INVALID_CREDENTIALS, error(401, "INVALID_CREDENTIALS"));
        assertEquals(LoginApi.Error.INCOMPLETE, error(403, "REGISTRATION_INCOMPLETE"));
        assertEquals(LoginApi.Error.HTTP, error(401, "REGISTRATION_INCOMPLETE"));
        assertEquals(LoginApi.Error.VALIDATION, error(400, "VALIDATION_ERROR"));
    }

    @Test public void handlesRateLimitsWithoutAutomaticRetry() {
        assertEquals(LoginApi.Error.RATE_LIMITED, LoginApi.parse(429, null, "75").error);
        assertEquals(75, LoginApi.parse(429, null, "75").retrySeconds);
        for (String value : new String[]{null, "-1", "invalid", "999999999999"}) {
            assertEquals(0, LoginApi.parse(429, null, value).retrySeconds);
        }
    }

    @Test public void mapsTransportFailures() {
        assertEquals(LoginApi.Error.NETWORK, LoginApi.failure(new IOException()).error);
        assertEquals(LoginApi.Error.TIMEOUT, LoginApi.failure(new SocketTimeoutException()).error);
        assertEquals(LoginApi.Error.TLS, LoginApi.failure(new SSLException("test")).error);
        assertEquals(LoginApi.Error.UNAVAILABLE, LoginApi.parse(503, "", null).error);
        assertEquals(LoginApi.Error.HTTP, LoginApi.parse(302, "", null).error);
    }

    @Test public void logoutUsesOnlyRefreshTokenAndRequiresNoContent() {
        for (int http : new int[]{204, 401, 503, 0}) {
            java.util.concurrent.atomic.AtomicInteger warnings = new java.util.concurrent.atomic.AtomicInteger();
            LoginApi.revoke((url, json, callback) -> {
                assertEquals("https://api.hackerlo.online/api/v1/auth/logout", url);
                assertEquals("{\"refreshToken\":\"fixture\"}", json);
                if (http == 0) callback.failure(new IOException("offline"));
                else callback.response(http, "", null);
                return () -> {};
            }, "fixture", warnings::incrementAndGet);
            assertEquals(http == 204 ? 0 : 1, warnings.get());
        }
    }
}
