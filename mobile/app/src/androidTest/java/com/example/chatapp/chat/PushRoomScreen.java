package com.example.chatapp.chat;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.core.storage.SessionManager;
import java.net.URI;
import java.util.List;
import okhttp3.OkHttpClient;
import org.json.JSONObject;

/** Exercise a real chat screen without launching the directory or registering an FCM token. */
public final class PushRoomScreen {
    private PushRoomScreen() {}

    public static ActivityScenario<ChatConversationActivity> open(
            SessionManager.Session owner, OkHttpClient offline, long roomId) {
        var runner = InstrumentationRegistry.getInstrumentation();
        Context context = new ContextWrapper(runner.getTargetContext().getApplicationContext()) {
            @Override public void startActivity(Intent intent) {}
        };
        runner.runOnMainSync(() -> ChatActivity.open(context, URI.create("https://example.invalid"),
                owner.accountId, owner, List.of(), offline));
        return ActivityScenario.launch(ChatConversationActivity.intent(context, roomId, 0));
    }

    public static void created(ChatConversationActivity screen, JSONObject message) {
        screen.onChatEvent("message.created", message);
    }
}
