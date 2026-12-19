package com.example.chatapp.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class ChatTextAdapterTest {
    @Test public void confirmedHistoryAndEventReplaceLocalBubbleOnlyOnce() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        ChatOutbox outbox = new ChatOutbox();
        ChatOutbox.Draft draft = outbox.queue(17, "Hello");
        ChatOutbox.Draft other = outbox.queue(17, "Next");
        JSONObject saved = new JSONObject().put("messageId", "51").put("conversationId", "17")
                .put("sender", new JSONObject().put("userId", "2")).put("clientMessageId", draft.id)
                .put("type", "TEXT").put("text", draft.text).put("attachments", new JSONArray())
                .put("createdAt", "2026-12-18T09:00:00Z");
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            MessageAdapter adapter = new MessageAdapter(2, (id, file) -> {}, ignored -> {});
            adapter.showDrafts(outbox.snapshot(17));
            assertEquals(2, adapter.getItemCount());
            assertEquals(draft.localId, adapter.getItemId(0));
            assertEquals(0, adapter.messageIdAt(0));
            assertTrue(ChatTextReceipt.accept(outbox, saved, 17, 2));
            adapter.showDrafts(outbox.snapshot(17));
            adapter.merge(context, List.of(saved), 0);
            adapter.merge(context, List.of(saved), 51);
            assertEquals(2, adapter.getItemCount());
            assertEquals(51, adapter.messageIdAt(0));
            assertEquals(other.localId, adapter.getItemId(1));
            assertEquals(0, adapter.messageIdAt(1));
            assertEquals(0, adapter.positionOf(51));
        });
    }
}
