package com.example.chatapp.auth;

import java.io.IOException;
import java.net.SocketTimeoutException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.Test;
import static org.junit.Assert.*;

public class LoginTransportTest {
    private static final class Result implements LoginApi.Callback {
        final CountDownLatch done = new CountDownLatch(1);
        int status;
        String json, retry;
        IOException failure;

        @Override public void response(int status, String json, String retry) {
            this.status = status;
            this.json = json;
            this.retry = retry;
            done.countDown();
        }

        @Override public void failure(IOException error) {
            failure = error;
            done.countDown();
        }
    }

    @Test public void postsPublicJsonAndReturnsRateLimit() throws Exception {
        AtomicReference<Request> sent = new AtomicReference<>();
        LoginApi.Transport http = new LoginApi.HttpTransport(new OkHttpClient.Builder()
                .addInterceptor(chain -> {
                    sent.set(chain.request());
                    return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                            .code(429).message("Limited").header("Retry-After", "60")
                            .body(ResponseBody.create("{}", null)).build();
                }));
        Result result = new Result();
        String json = "{\"phoneNumber\":\"0900000000\",\"password\":\"fixture\"}";
        http.postJson(LoginApi.URL, json, result);
        assertTrue(result.done.await(5, TimeUnit.SECONDS));
        Request request = sent.get();
        assertEquals("POST", request.method());
        assertEquals(LoginApi.URL, request.url().toString());
        assertNull(request.header("Authorization"));
        Buffer body = new Buffer();
        request.body().writeTo(body);
        assertEquals(json, body.readUtf8());
        assertEquals(429, result.status);
        assertEquals("60", result.retry);
        assertEquals("{}", result.json);
        assertNull(result.failure);
    }

    @Test public void logoutUsesFixedEndpointWithoutBearerEvenWhenOffline() throws Exception {
        AtomicReference<Request> sent = new AtomicReference<>();
        LoginApi.Transport http = new LoginApi.HttpTransport(new OkHttpClient.Builder()
                .addInterceptor(chain -> {
                    sent.set(chain.request());
                    throw new IOException("offline");
                }));
        Result result = new Result();
        http.postJson(LoginApi.LOGOUT_URL, "{}", result);
        assertTrue(result.done.await(5, TimeUnit.SECONDS));
        assertNotNull(result.failure);
        assertEquals("POST", sent.get().method());
        assertEquals("https://api.hackerlo.online/api/v1/auth/logout", sent.get().url().toString());
        assertNull(sent.get().header("Authorization"));
    }

    @Test public void timeoutIsReportedOnce() throws Exception {
        AtomicInteger calls = new AtomicInteger();
        LoginApi.Transport http = new LoginApi.HttpTransport(new OkHttpClient.Builder()
                .addInterceptor(chain -> {
                    calls.incrementAndGet();
                    throw new SocketTimeoutException();
                }));
        Result result = new Result();
        http.postJson(LoginApi.URL, "{}", result);
        assertTrue(result.done.await(5, TimeUnit.SECONDS));
        assertEquals(LoginApi.Error.TIMEOUT, LoginApi.failure(result.failure).error);
        assertEquals(1, calls.get());
    }

    @Test(expected = SecurityException.class)
    public void rejectsOtherDestinationsBeforeSending() {
        new LoginApi.HttpTransport(new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new IOException("Unexpected call");
        })).postJson("https://example.invalid/", "{}", new Result());
    }
}
