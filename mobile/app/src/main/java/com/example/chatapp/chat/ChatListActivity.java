package com.example.chatapp.chat;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import com.example.chatapp.R;
import com.example.chatapp.core.push.PushCoordinator;
import org.json.JSONException;
import org.json.JSONObject;

public final class ChatListActivity extends ChatDirectoryActivity {
    @Override protected void onResume() {
        super.onResume();
        if (!foreground || sessionIdentity() == null || isFinishing()) return;
        PushCoordinator.Target target = PushCoordinator.get(this).takeTarget(session.source);
        if (target == null || calls.isActive()) return;
        if (target.conversation == 0) {
            // A call tap only requests the current state. The user must still accept it.
            calls.changed(target.id);
            return;
        }
        runWhile(() -> foreground && !calls.isActive(), () -> {
            JSONObject message = session.data.getMessage(target.id);
            if (ChatData.id(message, "messageId") != target.id
                    || ChatData.id(message, "conversationId") != target.conversation) {
                throw new JSONException("Mismatched notification message");
            }
            JSONObject info = session.data.getConversation(target.conversation);
            boolean group = info != null && "GROUP".equals(info.optString("type"));
            new ChatHistoryPage.Detail(info, target.conversation, session.user, group);
            return group ? ConversationRow.Type.GROUP : ConversationRow.Type.DIRECT;
        }, type -> openConversation(target.conversation, target.id, type), this::loadError);
    }

    @Override
    protected void showInitialScreen(Bundle state) {
        showDirectory(R.layout.chat_activity_list, R.string.chat_title, R.string.chat_count,
                ChatDirectoryQuery.Source.CONVERSATIONS);
        ImageView search = findViewById(R.id.actionButton);
        search.setVisibility(View.VISIBLE);
        search.setContentDescription(getString(R.string.chat_search));
        search.setImageResource(R.drawable.lucide_search);
        search.setOnClickListener(view -> startActivity(new Intent(this, ChatSearchActivity.class)));
    }
}
