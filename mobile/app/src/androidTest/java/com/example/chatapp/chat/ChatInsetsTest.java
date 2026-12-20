package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.view.View;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import com.example.chatapp.group.GroupConversationActivity;
import java.io.IOException;
import java.net.URI;
import java.util.List;
import okhttp3.OkHttpClient;
import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class ChatInsetsTest {
    @After public void clearSession() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(ChatActivity::clearSession);
    }

    @Test public void directReservesSpaceForBarsCutoutAndKeyboardAfterRecreation() {
        exercise(false);
    }

    @Test public void groupAppliesInsetsOnlyOnce() {
        exercise(true);
    }

    private void exercise(boolean group) {
        var runner = InstrumentationRegistry.getInstrumentation();
        Context context = new ContextWrapper(runner.getTargetContext().getApplicationContext()) {
            @Override public void startActivity(Intent intent) {} // Launch only the room.
        };
        OkHttpClient offline = new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new IOException("Offline layout test");
        }).build();
        runner.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"),
                2, () -> "fixture", List.of(), offline));
        Intent intent = group ? new Intent(context, GroupConversationActivity.class).putExtra("chat_id", "17")
                : ChatConversationActivity.intent(context, 17, 0);
        try (ActivityScenario<ChatConversationActivity> screen = ActivityScenario.launch(intent)) {
            screen.onActivity(activity -> {
                View root = activity.findViewById(R.id.screenRoot);
                apply(root, Insets.NONE, 0, Insets.of(0, 72, 0, 48));
                apply(root, Insets.NONE, 320, Insets.of(0, 72, 0, 320));
                apply(root, Insets.NONE, 320, Insets.of(0, 72, 0, 320));
                apply(root, Insets.NONE, 0, Insets.of(0, 72, 0, 48));
            });
            screen.recreate();
            screen.onActivity(activity -> {
                View root = activity.findViewById(R.id.screenRoot);
                apply(root, Insets.of(95, 0, 0, 0), 0, Insets.of(95, 72, 0, 48));
                apply(root, Insets.of(0, 96, 80, 0), 250, Insets.of(0, 96, 80, 250));
            });
        }
    }

    private static void apply(View root, Insets cutout, int keyboard, Insets expected) {
        WindowInsetsCompat insets = new WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 72, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 48))
                .setInsets(WindowInsetsCompat.Type.displayCutout(), cutout)
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard))
                .build();
        ViewCompat.dispatchApplyWindowInsets(root, insets);
        assertEquals(expected, Insets.of(root.getPaddingLeft(), root.getPaddingTop(),
                root.getPaddingRight(), root.getPaddingBottom()));
    }
}
