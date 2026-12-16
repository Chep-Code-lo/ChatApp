package com.example.chatapp.chat;

import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import com.example.chatapp.R;

public final class ChatSearchActivity extends ChatDirectoryActivity {
    @Override
    protected void showInitialScreen(Bundle state) {
        showDirectory(R.layout.chat_activity_search, R.string.chat_search, R.string.chat_search_results);
        EditText input = findViewById(R.id.chatSearchInput);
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
}
