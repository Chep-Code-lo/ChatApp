package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.Call;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;

public class ChatSearchRequestTest {
    private static final URI BASE = URI.create("https://example.invalid/api/v1/");
    private static final String KEYWORD = "Nhóm + #&?/=%2F \uD83D\uDE03";
    private static final String PHONE = "+84 901 234 567";
    private static final String CURSOR = "a+/==%2F?&keyword=other#";
    private final List<Call> calls = new ArrayList<>();
    private final OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(this::fixture).build();
    private final ChatData data = new ChatData(BASE, () -> "fixture", offline);

    // The application interceptor always answers before DNS or a network connection.
    private Response fixture(Interceptor.Chain chain) {
        calls.add(chain.call());
        return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("fixture")
                .body(ResponseBody.create("{\"items\":[],\"nextCursor\":null,\"hasMore\":false}", null))
                .build();
    }

    private void assertSearch(Call call, String path, String keyword) {
        Request request = call.request();
        assertEquals("GET", request.method());
        assertNull(request.body());
        assertEquals("Bearer fixture", request.header("Authorization"));
        assertEquals("application/json", request.header("Accept"));
        assertEquals("https", request.url().scheme());
        assertEquals("example.invalid", request.url().host());
        assertEquals("/api/v1" + path, request.url().encodedPath());
        assertEquals(3, request.url().querySize());
        assertEquals("20", request.url().queryParameter("limit"));
        assertEquals(keyword, request.url().queryParameter("keyword"));
        assertEquals(CURSOR, request.url().queryParameter("cursor"));
        assertNull(request.url().fragment());
    }

    @Test public void searchesEncodeRawQueryValuesExactlyOnceAndRegisterTheActualCall() throws Exception {
        List<Call> registered = new ArrayList<>();
        assertFalse(data.getConversations(" " + KEYWORD + "\n", CURSOR, registered::add).getBoolean("hasMore"));
        data.searchMessages(9007199254740993L, KEYWORD, CURSOR, registered::add);
        data.searchUsers(" " + PHONE + " ", CURSOR, registered::add);
        assertEquals(3, calls.size());
        assertEquals(3, registered.size());
        assertSame(calls.get(0), registered.get(0));
        assertSame(calls.get(1), registered.get(1));
        assertSame(calls.get(2), registered.get(2));
        assertSearch(calls.get(0), "/conversations", KEYWORD);
        assertSearch(calls.get(1), "/conversations/9007199254740993/messages/search", KEYWORD);
        assertSearch(calls.get(2), "/users/search", PHONE);
    }

    @Test public void firstPagesOmitEmptyFiltersAndCountUnicodeCodePoints() throws Exception {
        data.getConversations(" \t", null);
        assertEquals("https://example.invalid/api/v1/conversations?limit=20",
                calls.get(0).request().url().toString());
        String emoji = "\uD83D\uDE03";
        for (String term : List.of(emoji.repeat(2), emoji.repeat(100))) {
            data.searchMessages(1, term, null);
            Request request = calls.get(calls.size() - 1).request();
            assertEquals(term, request.url().queryParameter("keyword"));
            assertNull(request.url().queryParameter("cursor"));
        }
        for (String term : List.of(emoji, emoji.repeat(101))) {
            assertThrows(IllegalArgumentException.class, () -> data.getConversations(term, null));
            assertThrows(IllegalArgumentException.class, () -> data.searchMessages(1, term, null));
            assertThrows(IllegalArgumentException.class, () -> data.searchUsers(term, null, null));
        }
        assertEquals(3, calls.size());
    }

    @Test public void invalidInputAndMissingSessionStopBeforeRegistration() {
        List<Call> registered = new ArrayList<>();
        assertThrows(IllegalArgumentException.class, () -> data.searchMessages(0, KEYWORD, null, registered::add));
        assertThrows(IllegalArgumentException.class, () -> data.searchMessages(1, null, null, registered::add));
        assertThrows(IllegalArgumentException.class, () -> data.searchMessages(1, "  ", null, registered::add));
        assertThrows(IllegalArgumentException.class, () -> data.searchMessages(1, KEYWORD, "", registered::add));
        assertThrows(IllegalArgumentException.class, () -> data.searchUsers(" ", null, registered::add));
        assertThrows(IllegalArgumentException.class, () -> data.searchUsers("Lan", null, registered::add));
        assertThrows(IllegalArgumentException.class, () -> data.searchUsers("09012", null, registered::add));
        assertThrows(IllegalArgumentException.class, () -> data.getConversations(KEYWORD, " \n", registered::add));
        ChatData signedOut = new ChatData(BASE, () -> null, offline);
        assertThrows(IOException.class, () -> signedOut.getConversations(KEYWORD, null, registered::add));
        assertTrue(registered.isEmpty());
        assertTrue(calls.isEmpty());
    }

    @Test public void cancelledBeforeExecutionCannotDeliverResults() throws Exception {
        AtomicReference<Call> obsolete = new AtomicReference<>();
        assertThrows(IOException.class, () -> data.searchMessages(1, KEYWORD, null, call -> {
            assertFalse(call.isExecuted());
            obsolete.set(call);
            call.cancel();
        }));
        assertTrue(obsolete.get().isCanceled());
        assertThrows(IOException.class, () -> data.getConversations(KEYWORD, null, Call::cancel));
        assertThrows(IOException.class, () -> data.searchUsers(PHONE, null, Call::cancel));
        assertFalse(data.getConversations(KEYWORD, null).getBoolean("hasMore"));
    }

    @Test public void callerCanCancelAnInFlightRequestEvenIfItsResponseIsReady() throws Exception {
        AtomicReference<Call> active = new AtomicReference<>();
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        OkHttpClient delayed = new OkHttpClient.Builder().addInterceptor(chain -> {
            Response response = fixture(chain);
            ready.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) throw new AssertionError("Cancellation timed out");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
            return response;
        }).build();
        ChatData search = new ChatData(BASE, () -> "fixture", delayed);
        FutureTask<?> task = new FutureTask<>(() -> search.searchMessages(1, KEYWORD, null, active::set));
        new Thread(task).start();
        try {
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            active.get().cancel();
        } finally {
            release.countDown();
        }
        ExecutionException failure = assertThrows(ExecutionException.class, () -> task.get(5, TimeUnit.SECONDS));
        assertTrue(failure.getCause() instanceof IOException);
    }
}
