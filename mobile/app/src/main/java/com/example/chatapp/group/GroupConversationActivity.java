package com.example.chatapp.group;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import com.example.chatapp.chat.ChatConversationActivity;

public final class GroupConversationActivity extends ChatConversationActivity {
    static Intent intent(Context context, long id) {
        return new Intent(context, GroupConversationActivity.class)
                .putExtra(GroupActivity.CHAT_ID, Long.toString(id));
    }

    @Override protected void showInitialScreen(Bundle state) {
        long id = GroupActivity.groupId(getIntent());
        if (id <= 0) {
            finish();
            return;
        }
        showConversation(id, 0, true);
    }
}
