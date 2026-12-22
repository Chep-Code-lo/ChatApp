package com.example.chatapp.chat;

import android.graphics.Bitmap;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.auth.LoginActivity;
import com.example.chatapp.R;
import java.io.File;
import java.io.FileOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static androidx.test.espresso.Espresso.*;
import static androidx.test.espresso.action.ViewActions.*;
import static androidx.test.espresso.matcher.ViewMatchers.*;
import static androidx.test.espresso.assertion.ViewAssertions.matches;

public class SharedLinksScreenTest {
    private android.view.View root() {
        return android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                .filter(v -> v.findViewById(R.id.mediaFileCount) != null).findFirst().orElseThrow();
    }

    private void checkCount(String text) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() ->
                org.junit.Assert.assertEquals(text, ((android.widget.TextView) root().findViewById(R.id.mediaFileCount)).getText().toString()));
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
            Thread.sleep(1500);
            Thread.sleep(1200);
            var runner = InstrumentationRegistry.getInstrumentation();
            try (var out = new FileOutputStream(new File(runner.getTargetContext().getCacheDir(),"links-full.png"))) {
                runner.getUiAutomation().takeScreenshot().compress(Bitmap.CompressFormat.PNG,100,out);
            }
            checkCount("Đã tải 12 liên kết"); runner.runOnMainSync(() -> root().findViewById(R.id.mediaFileContainer).scrollBy(0, 5000)); Thread.sleep(800);
            checkCount("Đã tải 24 liên kết");
            runner.runOnMainSync(() -> ((android.widget.EditText) root().findViewById(R.id.mediaFileSearch)).setText("github"));
            checkCount("Tìm thấy 2 trong 24 liên kết đã tải");
            runner.runOnMainSync(() -> root().findViewById(R.id.backButton).performClick());
        }
    }
}



