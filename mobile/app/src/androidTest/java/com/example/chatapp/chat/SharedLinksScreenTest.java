package com.example.chatapp.chat;

import android.os.SystemClock;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.auth.LoginActivity;
import com.example.chatapp.R;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class SharedLinksScreenTest {
    private android.view.View root() {
        return android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                .filter(v -> v.findViewById(R.id.mediaFileCount) != null).findFirst().orElseThrow();
    }

    private void checkCount(int resource, Object... args) {
        var runner = InstrumentationRegistry.getInstrumentation();
        String[] values = new String[2];
        long deadline = SystemClock.elapsedRealtime() + 5000;
        do {
            runner.runOnMainSync(() -> {
                android.widget.TextView count = root().findViewById(R.id.mediaFileCount);
                values[0] = count.getContext().getString(resource, args);
                values[1] = count.getText().toString();
            });
            if (values[0].equals(values[1])) return;
            SystemClock.sleep(50);
        } while (SystemClock.elapsedRealtime() < deadline);
        org.junit.Assert.assertEquals(values[0], values[1]);
    }

    @Test public void scrollAndSearchAcrossPages() throws Exception {
        try (var scenario = ActivityScenario.launch(LoginActivity.class)) {
            scenario.onActivity(host -> new ChatSharedLinks(host, (before, ok, fail) -> {
                try {
                    JSONArray messages = new JSONArray();
                    String[] sites = {"developer.android.com", "github.com", "docs.google.com", "figma.com",
                            "drive.google.com", "kotlinlang.org", "youtube.com", "openjdk.org",
                            "spring.io", "dev.mysql.com", "firebase.google.com", "maven.apache.org"};
                    for (int i = 0; i < sites.length; i++) {
                        String url = "https://" + sites[i] + (before == null ? "/" : "/project");
                        messages.put(new JSONObject().put("messageId", Integer.toString((before == null ? 50 : 30) - i))
                                .put("conversationId","81").put("sender",new JSONObject().put("userId","5"))
                                .put("text",url + "\n" + url));
                    }
                    JSONObject page = new JSONObject().put("items",messages).put("syncCursor","sync")
                            .put("hasMore",before == null);
                    if (before == null) page.put("nextCursor","older");
                    ok.accept(new ChatSharedLinks.Page(new ChatHistoryPage(null,81,page,false)));
                } catch (Exception e) { throw new AssertionError(e); }
            }).show());
            var runner = InstrumentationRegistry.getInstrumentation();
            checkCount(R.string.links_count, 12);
            runner.runOnMainSync(() -> root().findViewById(R.id.mediaFileContainer).scrollBy(0, 5000));
            checkCount(R.string.links_count, 24);
            runner.runOnMainSync(() -> ((android.widget.EditText) root().findViewById(R.id.mediaFileSearch)).setText("github"));
            checkCount(R.string.links_filtered, 2, 24);
            runner.runOnMainSync(() -> root().findViewById(R.id.backButton).performClick());
        }
    }
}
