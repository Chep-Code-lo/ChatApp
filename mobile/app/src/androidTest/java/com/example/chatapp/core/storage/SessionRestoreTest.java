package com.example.chatapp.core.storage;

import static org.junit.Assert.*;

import android.app.Instrumentation;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.IOException;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class SessionRestoreTest {
    private static final String ACCOUNT = "9007199254740993";
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final AtomicInteger requests = new AtomicInteger();
    private final AtomicInteger renewals = new AtomicInteger();
    private final Store store = new Store();
    private final AuthSessionManager sessions = new AuthSessionManager(store);
    private SessionRestore model;

    private static final class Store implements AuthSessionManager.Store {
        AuthSessionManager.Pair pair = new AuthSessionManager.Pair(Long.parseLong(ACCOUNT), "test-only", "fixture");
        @Override public AuthSessionManager.Pair read() { return pair; }
        @Override public void write(AuthSessionManager.Pair pair) { this.pair = pair; }
        @Override public void clear() { pair = null; }
    }

    private void start(Interceptor fixture) {
        start(fixture, (manager, owner, rejected) -> {
            throw new AssertionError("Unexpected refresh");
        });
    }

    private void start(Interceptor fixture, SessionRestore.Renewal renewal) {
        OkHttpClient client = new OkHttpClient.Builder()
                .dns(host -> { throw new AssertionError("Unexpected network call"); })
                .addInterceptor(chain -> {
                    requests.incrementAndGet();
                    assertEquals("GET", chain.request().method());
                    assertEquals("https://api.hackerlo.online/api/v1/users/me", chain.request().url().toString());
                    assertEquals("Bearer " + store.pair.access, chain.request().header("Authorization"));
                    return fixture.intercept(chain);
                }).build();
        runner.runOnMainSync(() -> {
            model = new SessionRestore(client, (manager, owner, rejected) -> {
                renewals.incrementAndGet();
                assertSame(sessions, manager);
                assertSame(sessions.currentHandle(), owner);
                assertEquals("test-only", rejected);
                return renewal.refresh(manager, owner, rejected);
            });
            model.check(sessions);
            model.check(sessions); // A recreated launcher joins the in-flight check.
        });
    }

    private void startExpired(Interceptor afterRenewal) {
        start(chain -> requests.get() == 1 ? error(chain, 401, "TOKEN_EXPIRED") : afterRenewal.intercept(chain),
                (manager, owner, rejected) -> manager.rotate(owner, "fixture", "renewed", "next-fixture"));
    }

    private static Response error(Interceptor.Chain chain, int status, String code) {
        return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(status).message("fixture").body(ResponseBody.create(
                        "{\"error\":{\"code\":\"" + code + "\"}}", null)).build();
    }

    private static Response response(Interceptor.Chain chain, int code, String id) {
        return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(code).message("fixture").body(ResponseBody.create("{\"userId\":\"" + id + "\"}", null)).build();
    }

    private void await(SessionRestore.State expected) {
        long deadline = SystemClock.uptimeMillis() + 10000;
        while (model.state().getValue() == SessionRestore.State.CHECKING && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(20);
        }
        assertEquals(expected, model.state().getValue());
    }

    @After public void release() {
        if (model != null) runner.runOnMainSync(model::onCleared);
    }

    @Test public void noStoredSessionOpensLoginWithoutNetwork() {
        store.pair = null;
        start(chain -> { throw new AssertionError("No credentials"); });
        await(SessionRestore.State.LOGIN);
        assertNull(model.verified());
        assertEquals(0, requests.get());
    }

    @Test public void verifiesExactOwnerBeforeHandingOffTheSameLiveHandle() throws Exception {
        start(chain -> response(chain, 200, ACCOUNT));
        await(SessionRestore.State.VERIFIED);
        assertSame(sessions.currentHandle(), model.verified());
        assertEquals(1, requests.get());
        sessions.clear(sessions.currentHandle());
        assertNull(model.verified());
    }

    @Test public void differentAccountCannotEnterChat() {
        start(chain -> response(chain, 200, "9007199254740992"));
        await(SessionRestore.State.LOGIN);
        assertNull(model.verified());
    }

    @Test public void unauthorizedOpensLoginAndDoesNotRetry() {
        start(chain -> error(chain, 401, "UNAUTHORIZED"));
        await(SessionRestore.State.LOGIN);
        assertNull(model.verified());
        assertEquals(1, requests.get());
    }

    @Test public void missingErrorCodeDoesNotTriggerRenewal() {
        start(chain -> response(chain, 401, ACCOUNT));
        await(SessionRestore.State.LOGIN);
        assertNull(model.verified());
        assertEquals(1, requests.get());
    }

    @Test public void forbiddenDoesNotTriggerRenewalEvenWithExpiryCode() {
        start(chain -> error(chain, 403, "TOKEN_EXPIRED"));
        await(SessionRestore.State.LOGIN);
        assertEquals(1, requests.get());
        assertNull(model.verified());
    }

    @Test public void expiredAccessVerifiesRenewedTokenBeforeHandoff() throws Exception {
        AuthSessionManager.Handle original = sessions.restore();
        startExpired(chain -> {
            assertNull(model.verified());
            assertEquals("Bearer renewed", chain.request().header("Authorization"));
            return response(chain, 200, ACCOUNT);
        });
        await(SessionRestore.State.VERIFIED);
        assertSame(original, model.verified());
        assertEquals("renewed", original.get());
        assertEquals("next-fixture", sessions.refreshToken(original));
        assertEquals(1, renewals.get());
        assertEquals(2, requests.get());
    }

    @Test public void renewedAccessCannotAuthorizeAnotherAccount() {
        startExpired(chain -> response(chain, 200, "9007199254740992"));
        await(SessionRestore.State.LOGIN);
        assertNull(model.verified());
        assertEquals(2, requests.get());
    }

    @Test public void secondExpiryOpensLoginWithoutAnotherRefresh() {
        startExpired(chain -> error(chain, 401, "TOKEN_EXPIRED"));
        await(SessionRestore.State.LOGIN);
        assertNull(model.verified());
        assertEquals(1, renewals.get());
        assertEquals(2, requests.get());
    }

    @Test public void invalidatedRefreshReturnsToLoginWithoutReplaying() {
        start(chain -> error(chain, 401, "TOKEN_EXPIRED"), (manager, owner, rejected) -> {
            manager.clear(owner);
            return false;
        });
        await(SessionRestore.State.LOGIN);
        assertNull(model.verified());
        assertNull(store.pair);
        assertEquals(1, renewals.get());
        assertEquals(1, requests.get());
    }

    @Test public void offlineAfterRotationRetriesOnlyProfileWithNewCredentials() {
        startExpired(chain -> {
            if (requests.get() == 2) throw new IOException("Offline");
            return response(chain, 200, ACCOUNT);
        });
        await(SessionRestore.State.UNAVAILABLE);
        assertNull(model.verified());
        assertEquals("next-fixture", store.pair.refresh);
        assertEquals(2, requests.get());
        runner.runOnMainSync(() -> model.check(sessions));
        await(SessionRestore.State.VERIFIED);
        assertEquals("renewed", model.verified().get());
        assertEquals(1, renewals.get());
        assertEquals(3, requests.get());
    }

    @Test public void replacementDuringRenewalCannotBeClearedOrVerified() {
        start(chain -> error(chain, 401, "TOKEN_EXPIRED"), (manager, owner, rejected) -> {
            manager.login(manager.beginLogin(), owner.accountId, "replacement", "new-fixture");
            return manager.rotate(owner, "fixture", "obsolete", "obsolete-fixture");
        });
        await(SessionRestore.State.UNAVAILABLE);
        assertNull(model.verified());
        assertEquals("replacement", sessions.currentHandle().get());
        assertEquals("new-fixture", store.pair.refresh);
        assertEquals(1, requests.get());
    }

    @Test public void lateProfileCannotVerifyAnAccessTokenItDidNotCheck() {
        startExpired(chain -> {
            sessions.rotate(sessions.currentHandle(), "next-fixture", "later", "later-fixture");
            return response(chain, 200, ACCOUNT);
        });
        await(SessionRestore.State.UNAVAILABLE);
        assertNull(model.verified());
        assertEquals("later", sessions.currentHandle().get());
        assertEquals(2, requests.get());
    }

    @Test public void transientFailureRetainsSavedSessionUntilExplicitRetry() {
        start(chain -> {
            if (requests.get() == 1) throw new IOException("Offline");
            return response(chain, 200, ACCOUNT);
        });
        await(SessionRestore.State.UNAVAILABLE);
        assertEquals(1, requests.get());
        assertNotNull(store.pair);
        assertNull(model.verified());
        runner.runOnMainSync(() -> model.check(sessions));
        await(SessionRestore.State.VERIFIED);
        assertEquals(2, requests.get());
    }

    @Test public void lateResponseCannotAuthorizeANewerLoginForTheSameAccount() {
        start(chain -> {
            sessions.login(sessions.beginLogin(), Long.parseLong(ACCOUNT), "replacement", "new-fixture");
            return response(chain, 200, ACCOUNT);
        });
        await(SessionRestore.State.UNAVAILABLE);
        assertNull(model.verified());
        assertEquals("replacement", sessions.currentHandle().get());
    }
}
