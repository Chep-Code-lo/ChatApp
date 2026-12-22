package com.example.chatapp.chat;

import static org.junit.Assert.*;

import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.EditText;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

/** No production credentials, provider or backend. Requests use the normal session and a fixture interceptor. */
@RunWith(AndroidJUnit4.class)
public class ChatAiFlowTest {
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final List<String> log = new CopyOnWriteArrayList<>();
    private ActivityScenario<ChatConversationActivity> screen;
    private volatile boolean timeout, failSettings, staleSettings, excluded;
    private volatile CountDownLatch pendingRewrite;
    private final Context context = new ContextWrapper(runner.getTargetContext().getApplicationContext()) {
        @Override public void startActivity(Intent intent) {}
    };
    private static final String SOURCE = "[{\"messageId\":\"42\",\"senderName\":\"Lan\","
            + "\"snippet\":\"Test snippet\",\"createdAt\":\"2026-12-17T18:15:45Z\"}]";

    @Before public void launch() {
        context.getSharedPreferences("assistant_options", Context.MODE_PRIVATE).edit()
                .putBoolean("870021.88107.context", true)
                .putBoolean("870021.88107.auto", true).putBoolean("870021.88107.fallback", true).apply();
        OkHttpClient client = new OkHttpClient.Builder().addInterceptor(chain -> fixture(chain.request())).build();
        runner.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"),
                870021, () -> "fixture", List.of(), client));
        screen = ActivityScenario.launch(ChatConversationActivity.intent(context, 88107, 0));
        await(host -> host.findViewById(R.id.chatSendButton).isEnabled());
    }

    @After public void cleanup() {
        if (screen != null) screen.close();
        runner.runOnMainSync(ChatActivity::clearSession);
        context.getSharedPreferences("assistant_options", Context.MODE_PRIVATE).edit()
                .remove("870021.88107.context").remove("870021.88107.auto")
                .remove("870021.88107.fallback").remove("870021.language").apply();
        assertFalse(log.stream().anyMatch(r -> r.startsWith("POST /conversations/88107/messages")));
    }

    @Test public void loadingShowsElapsedTimeAndLeavesWithTheResult() {
        pendingRewrite = new CountDownLatch(1);
        View[] wave = new View[1];
        try {
            screen.onActivity(host -> draft(host).setText("draft"));
            button(R.id.chatAiWrite);
            text(context.getResources().getStringArray(R.array.ai_modes)[0], true);
            await(host -> {
                for (View root : WindowInspector.getGlobalWindowViews()) {
                    View view = root.findViewById(R.id.aiWave);
                    if (view != null && view.isShown() && view.getWidth() > 0) {
                        wave[0] = view;
                        return true;
                    }
                }
                return false;
            });
            text(context.getString(R.string.ai_loading), false);
            if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                Bitmap[] first = new Bitmap[1];
                screen.onActivity(host -> first[0] = frame(wave[0]));
                await(host -> !first[0].sameAs(frame(wave[0])));
            }
            await(host -> {
                android.widget.Chronometer timer = wave[0].getRootView().findViewById(R.id.aiElapsed);
                return timer.isShown() && SystemClock.elapsedRealtime() - timer.getBase() >= 1000;
            });
        } finally {
            pendingRewrite.countDown();
        }
        text("Revised draft", false);
        screen.onActivity(host -> assertFalse(wave[0].isAttachedToWindow()));
    }

    private static Bitmap frame(View view) {
        Bitmap image = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(image));
        return image;
    }

    @Test public void draftPreviewApplyCancelAndTimeoutNeverSend() {
        String mode = context.getResources().getStringArray(R.array.ai_modes)[0];
        screen.onActivity(host -> draft(host).setText("draft"));
        button(R.id.chatAiWrite);
        text(mode, true);
        text("Revised draft", false);
        text(context.getString(android.R.string.cancel), true);
        screen.onActivity(host -> assertEquals("draft", draft(host).getText().toString()));
        button(R.id.chatAiWrite);
        text(mode, true);
        text(context.getString(R.string.ai_apply), true);
        screen.onActivity(host -> assertEquals("Revised draft", draft(host).getText().toString()));
        timeout = true;
        button(R.id.chatAiWrite);
        text(mode, true);
        text(context.getString(R.string.ai_timeout), false);
        text(context.getString(R.string.chat_close), true);
        screen.recreate();
        await(host -> draft(host).getText().toString().equals("Revised draft"));
        assertEquals(3, log.stream().filter(r -> r.startsWith("POST /ai/rewrite")).count());
    }

    @Test public void optOutStopsContextWithoutAProviderRequest() {
        button(R.id.chatAiMenu);
        text(context.getString(R.string.ai_settings), true);
        text(context.getString(R.string.ai_context), true);
        text(context.getString(R.string.ai_save), true);
        await(host -> log.stream().anyMatch(r -> r.startsWith("PUT /ai/settings")));
        await(host -> !context.getSharedPreferences("assistant_options", Context.MODE_PRIVATE)
                .getBoolean("870021.88107.context", true));
        button(R.id.chatAiWrite);
        text(context.getString(R.string.ai_replies), true);
        text(context.getString(R.string.ai_consent), false);
        assertFalse(log.stream().anyMatch(r -> r.contains("/ai/replies")));
    }

    @Test public void conflictReloadsSettingsAndNeverRetriesTheStaleConsent() {
        staleSettings = true;
        button(R.id.chatAiMenu);
        text(context.getString(R.string.ai_settings), true);
        text(context.getString(R.string.ai_save), true);
        await(host -> log.stream().filter(r -> r.startsWith("GET /ai/settings")).count() == 2);
        text(context.getString(R.string.ai_save), false);
        assertEquals(1, log.stream().filter(r -> r.startsWith("PUT /ai/settings")).count());
        assertTrue(log.stream().anyMatch(r -> r.contains("\"expectedRevision\":1")));
    }

    @Test public void failedSavePreservesExistingOptInButFailedOptOutStillStopsRequests() {
        failSettings = true;
        for (boolean revoke : new boolean[]{false, true}) {
            button(R.id.chatAiMenu);
            text(context.getString(R.string.ai_settings), true);
            if (revoke) text(context.getString(R.string.ai_context), true);
            text(context.getString(R.string.ai_save), true);
            text(context.getString(R.string.ai_busy), false);
            assertEquals(!revoke, context.getSharedPreferences("assistant_options", Context.MODE_PRIVATE)
                    .getBoolean("870021.88107.context", false));
            text(context.getString(R.string.chat_close), true);
        }
    }

    @Test public void unsharedMessageDoesNotSendUserBackToConsentSettings() {
        excluded = true;
        button(R.id.chatAiWrite);
        text(context.getString(R.string.ai_replies), true);
        text(context.getString(R.string.ai_reply_excluded), false);
        assertEquals(1, log.stream().filter(r -> r.contains("/ai/replies")).count());
        assertFalse(log.stream().anyMatch(r -> r.contains("/ai/settings")));
    }

    @Test public void smartReplyInsertsAndLeavesExistingDraft() {
        screen.onActivity(host -> draft(host).setText("Start"));
        button(R.id.chatAiWrite);
        text(context.getString(R.string.ai_replies), true);
        text("Suggestion B", true);
        screen.onActivity(host -> assertEquals("Start Suggestion B", draft(host).getText().toString()));
        assertEquals(1, log.stream().filter(r -> r.contains("/ai/replies")).count());
    }

    @Test public void summaryKeepsBoundaryAfterReadAndRotationAndSourcesNavigateWithinRoom() {
        await(host -> log.stream().anyMatch(r -> r.contains("/88107/read")));
        screen.recreate();
        await(host -> host.findViewById(R.id.chatSendButton).isEnabled());
        button(R.id.chatAiUnread);
        text("Fixture overview", false);
        assertTrue(log.stream().anyMatch(r -> r.contains("/ai/summary") && r.contains("original-boundary")));
        text("Test snippet", true);
        await(host -> host.findViewById(R.id.chatMessageText).isShown());
        button(R.id.chatAiMenu);
        text(context.getString(R.string.ai_ask), true);
        text(context.getResources().getStringArray(R.array.ai_questions)[0], true);
        text(context.getString(R.string.ai_ask_button), true);
        text("Fixture answer", false);
        text("Test snippet", true);
        assertEquals(1, log.stream().filter(r -> r.contains("/ai/ask")).count());
    }

    @Test public void anchoredQuestionNeverCopiesAnotherAuthorsMessageIntoThePrompt() {
        await(host -> host.findViewById(R.id.chatMessageBubble).performLongClick());
        text(context.getString(R.string.ai_ask_message), true);
        text(context.getString(R.string.ai_ask_button), true);
        text("Fixture answer", false);
        String request = log.stream().filter(r -> r.contains("/ai/ask")).findFirst().orElseThrow();
        assertTrue(request.contains("\"messageId\":\"42\""));
        assertFalse(request.contains("Meeting"));
    }

    @Test public void longPressSafetyRunsLocalAndOldTranslationPreferencesDoNotSendMessages() {
        await(host -> host.findViewById(R.id.chatMessageBubble).performLongClick());
        text(context.getString(R.string.ai_safety), true);
        text("Local fixture", false);
        assertTrue(log.stream().anyMatch(r -> r.contains("/safety-check") && r.contains("\"useAi\":false")));
        text(context.getString(R.string.chat_close), true);
        await(host -> host.findViewById(R.id.chatMessageBubble).performLongClick());
        text(context.getString(R.string.chat_translate_message), false);
        text(context.getString(R.string.chat_translation_language), false);
        assertEquals(ChatAiState.MODES.size(), context.getResources().getStringArray(R.array.ai_modes).length);
        assertFalse(log.stream().anyMatch(r -> r.contains("/translations")));
    }

    private static EditText draft(ChatConversationActivity host) { return host.findViewById(R.id.chatMessageInput); }

    private void button(int id) {
        if (id == R.id.chatAiWrite && context.getResources().getConfiguration().screenWidthDp < 420) {
            button(R.id.chatAiMenu);
            text(context.getString(R.string.ai_write), true);
            return;
        }
        await(host -> {
            View v = host.findViewById(id);
            return v != null && v.isShown() && v.isEnabled() && v.performClick();
        });
    }

    private void text(String label, boolean click) {
        await(host -> {
            for (View root : WindowInspector.getGlobalWindowViews()) {
                if (visit(root, label, click)) return true;
            }
            return false;
        });
    }

    private boolean visit(View v, String label, boolean click) {
        if (!v.isShown()) return false;
        if (v instanceof TextView && ((TextView) v).getText().toString().contains(label)) {
            if (!click) return true;
            if (v.isEnabled() && v instanceof com.google.android.material.materialswitch.MaterialSwitch) {
                android.widget.CompoundButton toggle = (android.widget.CompoundButton) v;
                boolean before = toggle.isChecked();
                toggle.performClick();
                return toggle.isChecked() != before;
            }
            if (v.isEnabled() && v.isClickable() && v.performClick()) return true;
            if (v.getParent() instanceof android.widget.ListView) {
                android.widget.ListView list = (android.widget.ListView) v.getParent();
                return list.performItemClick(v, list.getPositionForView(v), v.getId());
            }
        }
        if (v instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) v;
            for (int i = 0; i < group.getChildCount(); i++) if (visit(group.getChildAt(i), label, click)) return true;
        }
        return false;
    }

    private void await(Predicate<ChatConversationActivity> ready) {
        long end = SystemClock.uptimeMillis() + 10000;
        AtomicBoolean done = new AtomicBoolean();
        do {
            screen.onActivity(host -> done.set(ready.test(host)));
            if (done.get()) return;
            SystemClock.sleep(45);
        } while (SystemClock.uptimeMillis() < end);
        fail("Expected UI missing. Fixture requests " + log);
    }

    private Response fixture(Request request) throws java.io.IOException {
        String path = request.url().encodedPath().substring("/api/v1".length());
        if (!"Bearer fixture".equals(request.header("Authorization"))) throw new java.io.IOException();
        Buffer body = new Buffer();
        if (request.body() != null) request.body().writeTo(body);
        log.add(request.method() + " " + path + " " + body.readUtf8());
        int status = 200;
        String json;
        switch (path) {
            case "/conversations/88107":
                boolean read = log.stream().anyMatch(r -> r.contains("/88107/read"));
                json = "{\"conversationId\":\"88107\",\"type\":\"DIRECT\",\"name\":\"Lan\","
                        + (read ? "\"unreadCount\":0," : "\"unreadToken\":\"original-boundary\",\"unreadCount\":8,")
                        + "\"members\":[{\"userId\":\"870021\"},{\"userId\":\"3\"}]}";
                break;
            case "/conversations/88107/messages":
                json = "{\"items\":[{\"conversationId\":\"88107\",\"messageId\":\"42\",\"sender\":{\"userId\":\"3\","
                        + "\"displayName\":\"Lan\"},\"type\":\"TEXT\",\"text\":\"Meeting\",\"attachments\":[],"
                        + "\"createdAt\":\"2026-12-17T18:15:45Z\"}],\"syncCursor\":\"s42\",\"hasMore\":false}";
                break;
            case "/conversations/88107/read": status = 204; json = ""; break;
            case "/ai/rewrite":
                if (pendingRewrite != null) {
                    try {
                        if (!pendingRewrite.await(12, TimeUnit.SECONDS)) throw new java.io.IOException("Fixture timed out");
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        throw new java.io.IOException(stopped);
                    }
                }
                if (timeout) { status = 504; json = "{\"error\":{\"code\":\"AI_PROVIDER_TIMEOUT\"}}"; }
                else json = "{\"result\":\"Revised draft\",\"mode\":\"CORRECT_GRAMMAR\"}";
                break;
            case "/conversations/88107/ai/replies":
                if (excluded) {
                    status = 422;
                    json = "{\"error\":{\"code\":\"AI_CONTEXT_EMPTY\"}}";
                    break;
                }
                json = "{\"suggestions\":[{\"text\":\"A\"},{\"text\":\"Suggestion B\"},{\"text\":\"C\"}]}";
                break;
            case "/conversations/88107/ai/summary":
                json = "{\"conversationId\":\"88107\",\"messageCount\":1,\"overview\":\"Fixture overview\",\"sources\":" + SOURCE + "}";
                break;
            case "/conversations/88107/ai/ask":
                json = "{\"mode\":\"LLM\",\"answer\":\"Fixture answer\",\"sources\":" + SOURCE + "}";
                break;
            case "/messages/42/ai/safety-check":
                json = "{\"riskLevel\":\"HIGH\",\"analysisMode\":\"LOCAL\",\"explanation\":\"Local fixture\"}";
                break;
            case "/ai/settings":
                if (staleSettings && request.method().equals("PUT")) {
                    status = 409;
                    json = "{\"error\":{\"code\":\"AI_SETTINGS_CHANGED\"}}";
                } else if (failSettings && request.method().equals("PUT")) {
                    status = 503;
                    json = "{\"error\":{\"code\":\"AI_PROVIDER_UNAVAILABLE\"}}";
                } else json = "{\"languages\":[\"en\"],\"enabled\":true,\"revision\":1}";
                break;
            default: status = 404; json = "{}";
        }
        return new Response.Builder().request(request).code(status).protocol(Protocol.HTTP_1_1)
                .message("fixture").body(ResponseBody.create(json, null)).build();
    }
}
