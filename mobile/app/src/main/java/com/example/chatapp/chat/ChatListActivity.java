package com.example.chatapp.chat;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import com.example.chatapp.R;

public final class ChatListActivity extends ChatDirectoryActivity {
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
