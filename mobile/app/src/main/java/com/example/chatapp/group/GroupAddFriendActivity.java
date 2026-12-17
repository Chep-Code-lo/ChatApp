package com.example.chatapp.group;

import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.google.android.material.button.MaterialButton;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public class GroupAddFriendActivity extends GroupActivity {
    private static final String RESTORE_SEARCH = "search.submitted";
    private long chatId;
    private GroupPersonAdapter adapter;
    private EditText search;
    private TextView count, empty;
    private MaterialButton submit;
    private boolean loading, ready, sending;

    @Override protected void showInitialScreen(Bundle state) {
        chatId = groupId();
        if (getIntent().hasExtra(CHAT_ID) && chatId <= 0) {
            finish();
            return;
        }
        screen(R.layout.group_activity_add_friend,
                chatId > 0 ? R.string.group_ui_add_member_title : R.string.group_ui_find_title);
        search = findViewById(R.id.groupSearchFriendInput);
        count = findViewById(R.id.groupFriendResultCount);
        empty = findViewById(R.id.groupFriendEmpty);
        submit = findViewById(R.id.groupSendFriendRequestButton);
        RecyclerView list = findViewById(R.id.groupFriendRecycler);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new GroupPersonAdapter(state, accountId(), this::renderAction);
        list.setAdapter(adapter);
        if (chatId > 0) {
            search.setHint(R.string.group_ui_find_friend_name);
            ((TextView) findViewById(R.id.groupFriendTitle)).setText(R.string.group_ui_add_member_title);
            ((TextView) findViewById(R.id.groupFriendSubtitle)).setText(null);
        }
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (!ready) return;
                if (chatId > 0) showResults();
                else {
                    // Never send to recipients from an earlier search after the query changes.
                    ready = false;
                    adapter.submit(List.of(), accountId(), false, Set.of());
                    showStatus(0);
                    renderAction();
                }
            }
            @Override public void afterTextChanged(Editable s) { }
        });
        search.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_SEARCH) return false;
            searchNow();
            return true;
        });
        findViewById(R.id.groupSearchFriendButton).setOnClickListener(view -> searchNow());
        submit.setOnClickListener(view -> apply());
        renderAction();
    }

    @Override protected void onSaveInstanceState(@NonNull Bundle outState) {
        if (adapter != null && !sending) {
            adapter.save(outState, accountId());
            if (chatId == 0 && ready) outState.putBoolean(RESTORE_SEARCH, true);
        }
        super.onSaveInstanceState(outState);
    }

    @Override protected void onRestoreInstanceState(@NonNull Bundle state) {
        super.onRestoreInstanceState(state);
        if (adapter == null) return;
        if (!GroupPersonAdapter.canRestore(state, accountId())) search.setText("");
        else if (state.getBoolean(RESTORE_SEARCH)) searchNow();
    }

    @Override protected void refresh() {
        if (sending || loading) return;
        if (chatId > 0) load("");
        else if (ready) searchNow();
    }

    private void searchNow() {
        if (loading || sending) return;
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(search.getWindowToken(), 0);
        String term = search.getText().toString().strip();
        if (chatId == 0) {
            int length = term.codePointCount(0, term.length());
            if (length < 2 || length > 100) {
                search.setError(getString(R.string.chat_search_length));
                return;
            }
        }
        load(term);
    }

    private void load(String term) {
        loading = true;
        ready = false;
        if (chatId > 0) ((TextView) findViewById(R.id.groupFriendSubtitle)).setText(null);
        showStatus(R.string.group_ui_searching);
        renderAction();
        Set<Long> members = new HashSet<>();
        run(() -> {
            String title = null;
            if (chatId > 0) {
                JSONObject detail = get("/groups/" + chatId);
                String role = detail.getJSONObject("group").getString("role");
                if (detail.getLong("conversationId") != chatId || !"ACTIVE".equals(detail.getString("status"))
                        || !("OWNER".equals(role) || "ADMIN".equals(role))) return null;
                title = detail.getString("name");
                JSONArray rows = detail.getJSONArray("members");
                for (int i = 0; i < rows.length(); i++) members.add(rows.getJSONObject(i).getLong("userId"));
            }
            List<JSONObject> people = pages(chatId > 0 ? "/friends" : "/users/search?keyword=" + Uri.encode(term));
            return new Results(title, people);
        }, results -> {
            loading = false;
            if (results == null) {
                showStatus(R.string.group_ui_permission_denied);
                renderAction();
                return;
            }
            if (chatId > 0) {
                ((TextView) findViewById(R.id.groupFriendSubtitle)).setText(
                        getString(R.string.group_ui_add_member_subtitle, results.title));
            }
            adapter.submit(results.people, accountId(), chatId > 0, members);
            ready = true;
            showResults();
            renderAction();
        }, () -> {
            loading = false;
            showStatus(R.string.group_ui_contacts_failed);
            renderAction();
        });
    }

    private void showStatus(int message) {
        count.setText(null);
        findViewById(R.id.groupFriendRecycler).setVisibility(message == 0 ? View.VISIBLE : View.GONE);
        empty.setVisibility(message == 0 ? View.GONE : View.VISIBLE);
        if (message != 0) empty.setText(message);
        empty.setOnClickListener(message == R.string.group_ui_contacts_failed ? view -> searchNow() : null);
    }

    private void showResults() {
        if (chatId > 0) adapter.filter(search.getText().toString());
        int size = adapter.getItemCount();
        showStatus(size == 0 ? R.string.group_ui_no_user_results : 0);
        count.setText(getString(R.string.group_ui_contact_count, size));
    }

    private void renderAction() {
        int size = ready ? adapter.selection().size() : 0;
        search.setEnabled(!loading && !sending);
        findViewById(R.id.groupSearchFriendButton).setEnabled(!loading && !sending);
        submit.setEnabled(!sending && size > 0);
        if (sending) submit.setText(chatId > 0 ? R.string.group_ui_adding_members : R.string.group_ui_request_sending);
        else submit.setText(getString(chatId > 0 ? R.string.group_ui_add_member_count : R.string.group_ui_request_count, size));
    }

    private void apply() {
        List<Long> selected = adapter.selection();
        if (!ready || sending || selected.isEmpty()) return;
        sending = true;
        adapter.lock(true);
        renderAction();
        run(() -> {
            if (chatId > 0) {
                post("/groups/" + chatId + "/members", new JSONObject().put("userIds", new JSONArray(selected)));
                return selected.size();
            }
            int confirmed = 0;
            for (long id : selected) {
                if (Thread.currentThread().isInterrupted()) break;
                try {
                    JSONObject result = post("/friend-requests", new JSONObject().put("receiverId", id));
                    if (result.getLong("receiverId") != id || !"PENDING".equals(result.getString("status"))) break;
                    confirmed++;
                } catch (Exception failure) {
                    // One request per receiver. Stop on an ambiguous response and reconcile via GET.
                    break;
                }
            }
            return confirmed;
        }, confirmed -> {
            if (chatId > 0) {
                Toast.makeText(this, R.string.group_ui_members_added, Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            String result = confirmed == selected.size() ? getString(R.string.group_ui_request_success)
                    : getString(R.string.group_ui_request_incomplete, confirmed, selected.size());
            Toast.makeText(this, result, Toast.LENGTH_LONG).show();
            sending = false;
            adapter.lock(false);
            searchNow();
        }, () -> {
            sending = false;
            adapter.lock(false);
            Toast.makeText(this, R.string.group_ui_add_member_failed, Toast.LENGTH_SHORT).show();
            refresh();
        });
    }

    private static final class Results {
        final String title;
        final List<JSONObject> people;

        Results(String title, List<JSONObject> people) {
            this.title = title;
            this.people = people;
        }
    }
}
