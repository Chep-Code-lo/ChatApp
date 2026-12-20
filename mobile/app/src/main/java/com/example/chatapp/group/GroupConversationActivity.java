package com.example.chatapp.group;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import com.example.chatapp.R;
import com.example.chatapp.chat.ChatConversationActivity;

public final class GroupConversationActivity extends ChatConversationActivity {
    static Intent intent(Context context, long id) {
        return intent(context, id, 0);
    }

    public static Intent intent(Context context, long id, long messageId) {
        Intent room = new Intent(context, GroupConversationActivity.class)
                .putExtra(GroupActivity.CHAT_ID, Long.toString(id));
        if (messageId > 0) room.putExtra(MESSAGE_ID, messageId);
        return room;
    }

    @Override protected void showInitialScreen(Bundle state) {
        long id = GroupActivity.groupId(getIntent());
        if (id <= 0) {
            finish();
            return;
        }
        showConversation(id, getIntent().getLongExtra(MESSAGE_ID, 0), true);
        // Group management must remain reachable even if message history is unavailable.
        View.OnClickListener details = view -> {
            if (sessionIdentity() != null && !isFinishing()) {
                startActivity(GroupDetailActivity.intent(this, id).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
            }
        };
        findViewById(R.id.chatConversationAvatar).setOnClickListener(details);
        findViewById(R.id.toolbarTitle).setOnClickListener(details);
    }
}
