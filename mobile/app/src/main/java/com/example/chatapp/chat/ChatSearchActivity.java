package com.example.chatapp.chat;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import com.example.chatapp.R;
import com.example.chatapp.chat.ChatDirectoryQuery.Source;
import org.json.JSONObject;

public final class ChatSearchActivity extends ChatDirectoryActivity {
    private static final String PEOPLE = "searchPeople";
    private static final String CONVERSATION = "conversationId";
    private static final String GROUP = "group";
    private static final String MESSAGE = "messageId";
    private long conversation;
    private ConversationRow.Type type;
    private Source mode = Source.CONVERSATIONS;

    static Intent messages(Context context, long conversation, boolean group) {
        return new Intent(context, ChatSearchActivity.class)
                .putExtra(CONVERSATION, conversation).putExtra(GROUP, group);
    }

    static long selectedMessage(Intent result, long conversation) {
        if (result == null || conversation <= 0 || result.getLongExtra(CONVERSATION, 0) != conversation) {
            return 0;
        }
        return Math.max(0, result.getLongExtra(MESSAGE, 0));
    }

    @Override
    protected void showInitialScreen(Bundle state) {
        if (getIntent().hasExtra(CONVERSATION)) {
            conversation = getIntent().getLongExtra(CONVERSATION, 0);
            if (conversation <= 0) {
                finish();
                return;
            }
            mode = Source.MESSAGES;
            type = getIntent().getBooleanExtra(GROUP, false)
                    ? ConversationRow.Type.GROUP : ConversationRow.Type.DIRECT;
        } else if (getIntent().getBooleanExtra(PEOPLE, false)) {
            mode = Source.USERS;
        }
        showDirectory(R.layout.chat_activity_search, R.string.chat_search, R.string.chat_search_results, mode);
        EditText input = findViewById(R.id.chatSearchInput);
        TextView heading = findViewById(R.id.chatSearchHeading);
        if (mode == Source.MESSAGES) {
            heading.setText(R.string.chat_search_messages);
            input.setHint(R.string.chat_search_message_hint);
        } else if (mode == Source.USERS) {
            heading.setText(R.string.chat_search_people);
            input.setHint(R.string.chat_search_person_hint);
        } else {
            ImageView people = findViewById(R.id.actionButton);
            people.setVisibility(View.VISIBLE);
            people.setImageResource(R.drawable.lucide_user);
            people.setContentDescription(getString(R.string.chat_search_people));
            people.setOnClickListener(view -> startActivity(new Intent(this, ChatSearchActivity.class)
                    .putExtra(PEOPLE, true)));
        }
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) {
                return false;
            }
            searchFor(view.getText().toString(), true);
            return true;
        });
        findViewById(R.id.chatSearchClear).setOnClickListener(view -> input.setText(""));
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence text, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence text, int start, int before, int count) {}

            @Override public void afterTextChanged(Editable text) {
                searchFor(text.toString(), false);
            }
        });
    }

    @Override
    ChatDirectoryPage fetchPage(ChatDirectoryQuery request, String cursor) throws Exception {
        if (mode == Source.MESSAGES) {
            JSONObject page = session.data.searchMessages(conversation, request.keyword, cursor, request::register);
            return ChatDirectoryPage.messages(conversation, type, page, this::messagePreview);
        }
        if (mode == Source.USERS) {
            // Keep the existing direct-chat contact picker separate from both shared search routes.
            JSONObject page = session.data.get("/users" + PAGE + ChatData.parameter("q", request.keyword)
                    + ChatData.parameter("after", cursor));
            return new ChatDirectoryPage(Source.USERS, page, this::messagePreview);
        }
        return super.fetchPage(request, cursor);
    }

    @Override
    void openRow(ConversationRow row) {
        if (mode != Source.MESSAGES) {
            super.openRow(row);
            return;
        }
        if (!foreground || isFinishing() || row.source != mode || row.id != conversation
                || row.type != type || row.anchor <= 0) return;
        setResult(RESULT_OK, new Intent().putExtra(CONVERSATION, conversation).putExtra(MESSAGE, row.anchor));
        finish();
    }
}
