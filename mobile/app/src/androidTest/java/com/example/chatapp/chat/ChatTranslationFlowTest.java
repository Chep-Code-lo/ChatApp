package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Instrumentation;
import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.os.SystemClock;
import android.view.View;
import android.view.inspector.WindowInspector;
import android.widget.ListView;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import com.example.chatapp.core.utils.QuantityText;
import com.example.chatapp.group.GroupConversationActivity;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class ChatTranslationFlowTest {
    private static final String ROOM = "/api/v1/conversations/17";
    private static final String TRANSLATION = "/api/v1/messages/42/translations";
    private static final String LANGUAGES = "/api/v1/translation/languages";
    private final Instrumentation runner = InstrumentationRegistry.getInstrumentation();
    private final List<String> aiRequests = new CopyOnWriteArrayList<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private volatile int getStatus = 200;
    private volatile int postStatus = 200;
    private volatile String returnedId = "42";
    private boolean useSettings;
    private boolean group;

    @Test public void savedLanguageTranslatesOnExplicitRequestWithoutPickingAgain() {
        useSettings = true;
        try (var screen = launch()) {
            await(screen, "message", host -> {
                View bubble = host.findViewById(R.id.chatMessageBubble);
                return bubble != null && bubble.isShown() && bubble.performLongClick();
            });
            assertEquals(0, requests.size());
            choose(screen, runner.getTargetContext().getString(R.string.chat_translate_message));
            verifyAndHide(screen, R.id.chatTranslationText, "Xin chào");
            assertEquals(1, requests.size());
            assertEquals("vi", requests.get(0).url().queryParameter("targetLanguage"));
        }
    }

    @Test public void groupUsesTheSameManualTranslationWithoutReadingAiSettings() throws Exception {
        group = true;
        getStatus = 404;
        try (var screen = launch()) {
            translate(screen, 0);
            verifyAndHide(screen, R.id.chatTranslationText, "Xin chào");
            assertEquals(2, requests.size());
            assertEquals("GET", requests.get(0).method());
            assertEquals("POST", requests.get(1).method());
            Buffer body = new Buffer();
            requests.get(1).body().writeTo(body);
            JSONObject payload = new JSONObject(body.readUtf8());
            assertEquals(1, payload.length());
            assertEquals("vi", payload.getString("targetLanguage"));
        }
    }

    @After public void clearSession() {
        runner.runOnMainSync(ChatActivity::clearSession);
        assertTrue(aiRequests.isEmpty());
    }

    @Test public void translatesOnlyByRequestAndUsesPostOnlyOnCacheMiss() throws Exception {
        try (var screen = launch()) {
            translate(screen, 0);
            verifyAndHide(screen, R.id.chatTranslationText, "Xin chào");
            assertEquals(1, requests.size());
            getStatus = 404;
            translate(screen, 1);
            verifyAndHide(screen, R.id.chatTranslationText, "Xin chào");
            assertEquals(3, requests.size());
            for (int i = 0; i < 2; i++) {
                assertEquals("GET", requests.get(i).method());
                assertEquals("targetLanguage=vi", requests.get(i).url().query());
            }
            Request post = requests.get(2);
            assertEquals("POST", post.method());
            Buffer body = new Buffer();
            post.body().writeTo(body);
            JSONObject json = new JSONObject(body.readUtf8());
            assertEquals(1, json.length());
            assertEquals("vi", json.getString("targetLanguage"));
        }
    }

    @Test public void limitsUnavailableAndWrongReceiptsKeepOriginalWithoutAutomaticRetry() {
        try (var screen = launch()) {
            getStatus = 429;
            translate(screen, 0);
            verifyAndHide(screen, R.id.chatTranslationStatus,
                    QuantityText.format(runner.getTargetContext().getResources(), R.plurals.chat_translation_wait, 15));
            getStatus = 404;
            postStatus = 503;
            translate(screen, 1);
            verifyAndHide(screen, R.id.chatTranslationStatus,
                    runner.getTargetContext().getString(R.string.chat_translation_unavailable));
            postStatus = 404;
            translate(screen, 3);
            verifyAndHide(screen, R.id.chatTranslationStatus,
                    runner.getTargetContext().getString(R.string.chat_translation_not_found));
            getStatus = 200;
            returnedId = "41";
            translate(screen, 5);
            verifyAndHide(screen, R.id.chatTranslationStatus,
                    runner.getTargetContext().getString(R.string.chat_translation_failed));
            assertEquals(6, requests.size());
        }
    }

    private ActivityScenario<ChatConversationActivity> launch() {
        Context context = new ContextWrapper(runner.getTargetContext().getApplicationContext()) {
            @Override public void startActivity(Intent intent) {}
        };
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> fixture(chain.request())).build();
        runner.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"),
                2, () -> "fixture", List.of(), offline));
        return ActivityScenario.launch(group
                ? new Intent(context, GroupConversationActivity.class).putExtra("chat_id", "17")
                : ChatConversationActivity.intent(context, 17, 0));
    }

    private Response fixture(Request request) {
        String path = request.url().encodedPath();
        if (path.contains("/ai/")) aiRequests.add(path);
        int status = 200;
        String body;
        if (ROOM.equals(path)) {
            body = "{\"conversationId\":\"17\",\"type\":\"" + (group ? "GROUP" : "DIRECT") + "\",\"name\":\"Lan\","
                    + "\"members\":[{\"userId\":\"2\",\"lastReadMessageId\":\"42\"},{\"userId\":\"3\"}]}";
        } else if ((ROOM + "/messages").equals(path)) {
            body = "{\"items\":[{\"conversationId\":\"17\",\"messageId\":\"42\",\"sender\":{\"userId\":\"3\","
                    + "\"displayName\":\"Lan\"},\"type\":\"TEXT\",\"text\":\"Hello\",\"attachments\":[],"
                    + "\"createdAt\":\"2026-12-17T18:15:45Z\"}],\"syncCursor\":\"s42\",\"hasMore\":false}";
        } else if (useSettings && "/api/v1/users/me/settings".equals(path)) {
            body = "{\"translationLanguage\":\"vi\"}";
        } else if (LANGUAGES.equals(path)) {
            body = "en".equals(request.url().queryParameter("cursor"))
                    ? "{\"items\":[{\"code\":\"vi\",\"displayName\":\"Tiếng Việt\"}],\"hasMore\":false}"
                    : "{\"items\":[{\"code\":\"en\",\"displayName\":\"English\"}],\"hasMore\":true,\"nextCursor\":\"en\"}";
        } else if (TRANSLATION.equals(path)) {
            requests.add(request);
            status = request.method().equals("GET") ? getStatus : postStatus;
            body = status == 200 ? "{\"messageId\":\"" + returnedId + "\",\"targetLanguage\":\"vi\","
                    + "\"sourceLanguage\":\"en\",\"translatedText\":\"Xin chào\"}" : "{}";
        } else {
            status = 400;
            body = "{}";
        }
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture")
                .code(status).header("Retry-After", "15").body(ResponseBody.create(body, null)).build();
    }

    private void translate(ActivityScenario<ChatConversationActivity> screen, int previousRequests) {
        await(screen, "message", host -> {
            View bubble = host.findViewById(R.id.chatMessageBubble);
            return bubble != null && bubble.isShown() && bubble.performLongClick();
        });
        choose(screen, runner.getTargetContext().getString(R.string.chat_translate_message));
        await(screen, "second language page", host -> {
            ArrayList<View> matches = new ArrayList<>();
            for (View window : WindowInspector.getGlobalWindowViews()) {
                window.findViewsWithText(matches, "Tiếng Việt", View.FIND_VIEWS_WITH_TEXT);
            }
            return !matches.isEmpty();
        });
        assertEquals(previousRequests, requests.size());
        choose(screen, "Tiếng Việt");
    }

    // Use the visible list item, as in ChatAiFlowTest. Window animations move touch coordinates.
    private void choose(ActivityScenario<ChatConversationActivity> screen, String label) {
        await(screen, label, host -> {
            for (View window : WindowInspector.getGlobalWindowViews()) {
                if (!window.hasWindowFocus()) continue;
                ArrayList<View> matches = new ArrayList<>();
                window.findViewsWithText(matches, label, View.FIND_VIEWS_WITH_TEXT);
                for (View item : matches) {
                    if (!item.isShown() || !item.isEnabled() || !(item instanceof TextView)
                            || !label.contentEquals(((TextView) item).getText())
                            || !(item.getParent() instanceof ListView)) continue;
                    ListView list = (ListView) item.getParent();
                    int index = list.getPositionForView(item);
                    if (index >= 0) return list.performItemClick(item, index, list.getItemIdAtPosition(index));
                }
            }
            return false;
        });
    }

    private void verifyAndHide(ActivityScenario<ChatConversationActivity> screen, int id, String expected) {
        await(screen, expected, host -> {
            TextView result = host.findViewById(id);
            if (result == null || !result.isShown() || !expected.contentEquals(result.getText())) return false;
            assertEquals("Hello", host.<TextView>findViewById(R.id.chatMessageText).getText().toString());
            assertTrue(host.findViewById(R.id.chatTranslateMessage).performClick());
            return true;
        });
        await(screen, "hide", host -> {
            View panel = host.findViewById(R.id.chatTranslationPanel);
            return panel != null && !panel.isShown();
        });
        for (Request request : requests) {
            assertEquals("Bearer fixture", request.header("Authorization"));
            assertEquals("example.invalid", request.url().host());
        }
    }

    private void await(ActivityScenario<ChatConversationActivity> screen, String step,
                       Predicate<ChatConversationActivity> ready) {
        long end = SystemClock.uptimeMillis() + 15_000;
        AtomicBoolean done = new AtomicBoolean();
        while (SystemClock.uptimeMillis() < end) {
            screen.onActivity(host -> done.set(ready.test(host)));
            if (done.get()) return;
            SystemClock.sleep(40);
        }
        fail("Timed out waiting for " + step);
    }
}
