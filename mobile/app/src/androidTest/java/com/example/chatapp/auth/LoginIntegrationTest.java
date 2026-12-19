package com.example.chatapp.auth;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.example.chatapp.core.network.ApiClient;
import java.io.IOException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.Call;
import okhttp3.Interceptor;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class LoginIntegrationTest {
    private static final class Result implements LoginApi.Callback {
        final CountDownLatch done = new CountDownLatch(1);
        int status;
        String body, retryAfter;
        IOException failure;

        @Override public void response(int status, String body, String retryAfter) {
            this.status = status;
            this.body = body;
            this.retryAfter = retryAfter;
            done.countDown();
        }

        @Override public void failure(IOException error) {
            failure = error;
            done.countDown();
        }
    }

    // Every test request ends at the application interceptor, before DNS or a socket.
    private static LoginApi.Transport offline(Interceptor fixture) {
        return new LoginIntegration(client(fixture)).transport();
    }

    private static OkHttpClient client(Interceptor fixture) {
        return new OkHttpClient.Builder()
                .dns(host -> { throw new UnknownHostException("Network disabled in test"); })
                .addInterceptor(fixture).build();
    }

    @Test public void applicationInstallsLoginWithRedirectsAndRetriesDisabled() {
        assertTrue(LoginActivity.services instanceof LoginIntegration);
        assertNotNull(LoginActivity.services.transport());
        assertFalse(ApiClient.HTTP.followRedirects());
        assertFalse(ApiClient.HTTP.followSslRedirects());
        assertFalse(ApiClient.HTTP.retryOnConnectionFailure());
    }

    @Test public void refusesOtherOriginsBeforeCreatingACall() {
        LoginApi.Transport transport = new LoginIntegration(request -> {
            throw new AssertionError("Untrusted endpoint reached the HTTP client");
        }).transport();
        assertThrows(SecurityException.class, () -> transport.postJson(
                "https://example.invalid/api/v1/auth/login", "{}", new Result()));
    }

    @Test public void postsExactJsonWithoutBearerAndForwardsRateLimit() throws Exception {
        AtomicReference<Request> seen = new AtomicReference<>();
        AtomicInteger attempts = new AtomicInteger();
        String response = "{\"error\":{\"code\":\"RATE_LIMITED\"}}";
        LoginApi.Transport transport = offline(chain -> {
            attempts.incrementAndGet();
            seen.set(chain.request());
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(429).message("fixture").header("Retry-After", "75")
                    .body(ResponseBody.create(response, MediaType.get("application/json"))).build();
        });
        String payload = LoginApi.request(" 0000000000 ", "  fixture \"abc\"  ");
        Result result = new Result();
        transport.postJson(LoginApi.URL, payload, result);
        assertTrue(result.done.await(10, TimeUnit.SECONDS));
        assertNull(result.failure);
        assertEquals(1, attempts.get());
        Request request = seen.get();
        assertEquals("https://api.hackerlo.online/api/v1/auth/login", request.url().toString());
        assertEquals("POST", request.method());
        assertNull(request.header("Authorization"));
        assertTrue(request.body().isOneShot());
        assertEquals("application", request.body().contentType().type());
        assertEquals("json", request.body().contentType().subtype());
        Buffer bytes = new Buffer();
        request.body().writeTo(bytes);
        assertEquals(payload, bytes.readUtf8());
        assertEquals(429, result.status);
        assertEquals(response, result.body);
        assertEquals("75", result.retryAfter);
    }

    @Test public void forwardsTimeoutWithoutReplayingCredentials() throws Exception {
        AtomicInteger attempts = new AtomicInteger();
        LoginApi.Transport transport = offline(chain -> {
            attempts.incrementAndGet();
            throw new SocketTimeoutException("fixture");
        });
        Result result = new Result();
        transport.postJson(LoginApi.URL, "{}", result);
        assertTrue(result.done.await(10, TimeUnit.SECONDS));
        assertTrue(result.failure instanceof SocketTimeoutException);
        assertEquals(1, attempts.get());
    }

    @Test public void cancelStopsTheInFlightCall() throws Exception {
        AtomicReference<Call> call = new AtomicReference<>();
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch idle = new CountDownLatch(1);
        OkHttpClient client = client(chain -> {
            call.set(chain.call());
            started.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            throw new IOException("fixture stopped");
        });
        client.dispatcher().setIdleCallback(idle::countDown);
        Result result = new Result();
        LoginApi.Cancel pending = new LoginIntegration(client).transport().postJson(LoginApi.URL, "{}", result);
        try {
            assertTrue(started.await(10, TimeUnit.SECONDS));
            assertFalse(call.get().isCanceled());
            pending.cancel();
            assertTrue(call.get().isCanceled());
        } finally {
            release.countDown();
        }
        assertTrue(idle.await(10, TimeUnit.SECONDS));
        assertEquals(1L, result.done.getCount());
    }
}
