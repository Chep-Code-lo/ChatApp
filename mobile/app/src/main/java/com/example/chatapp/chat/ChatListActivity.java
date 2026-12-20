package com.example.chatapp.chat;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import androidx.lifecycle.Lifecycle;
import com.example.chatapp.R;
import com.example.chatapp.core.push.PushCoordinator;
import org.json.JSONException;
import org.json.JSONObject;

public final class ChatListActivity extends ChatDirectoryActivity {
    private boolean checkingTap;

    @Override protected void onResume() {
        super.onResume();
        main.post(this::openNotification);
    }

    @Override protected void onCallAudioChanged(boolean needsMicrophone) {
        if (!needsMicrophone) main.post(this::openNotification);
    }

    private boolean readyForTap() {
        return foreground && !isFinishing() && sessionIdentity() != null && !calls.isActive()
                && getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED);
    }

    private void openNotification() {
        if (checkingTap || !readyForTap()) return;
        PushCoordinator push = PushCoordinator.get(this);
        PushCoordinator.Target target = push.peekTarget(session.source);
        if (target == null) return;
        if (target.conversation == 0) {
            // A call tap only requests the current state. The user must still accept it.
            if (push.takeTarget(session.source) == target) calls.changed(target.id);
            return;
        }
        // Leave the tap pending across rotation until both REST checks have completed.
        checkingTap = true;
        run(() -> {
            JSONObject message = session.data.getMessage(target.id);
            if (ChatData.id(message, "messageId") != target.id
                    || ChatData.id(message, "conversationId") != target.conversation) {
                throw new JSONException("Mismatched notification message");
            }
            JSONObject info = session.data.getConversation(target.conversation);
            boolean group = info != null && "GROUP".equals(info.optString("type"));
            new ChatHistoryPage.Detail(info, target.conversation, session.user, group);
            return group ? ConversationRow.Type.GROUP : ConversationRow.Type.DIRECT;
        }, type -> finishNotification(target, type), () -> finishNotification(target, null));
    }

    private void finishNotification(PushCoordinator.Target target, ConversationRow.Type type) {
        checkingTap = false;
        if (!readyForTap()) return;
        PushCoordinator push = PushCoordinator.get(this);
        // An old request cannot open a stale room or steal the next tap.
        if (push.peekTarget(session.source) != target) {
            openNotification();
            return;
        }
        if (push.takeTarget(session.source) != target) return;
        if (type == null) loadError();
        else openConversation(target.conversation, target.id, type);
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
