package com.example.chatapp.group;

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
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.example.chatapp.core.utils.FriendPhone;
import com.example.chatapp.core.utils.QuantityText;
import com.google.android.material.button.MaterialButton;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public class GroupAddFriendActivity extends GroupActivity {
    @Override GroupEventRouter.Screen eventScreen() {
        return groupId() > 0 ? GroupEventRouter.Screen.ADD_MEMBERS : GroupEventRouter.Screen.CONTACTS;
    }

    private static final String RESTORE_SEARCH = "search.submitted";
    private static final String RESTORE_RESULTS = "search.results";
    private long chatId;
    private GroupPersonAdapter adapter;
    private EditText search;
    private TextView count, empty;
    private MaterialButton submit, more;
    private FriendSearch query;
    private int request;
    private boolean loading, ready, sending;

    private boolean restoringState;
    private AlertDialog unfriendDialog;

    @Override protected void showInitialScreen(Bundle state) {
        chatId = groupId();
        restoringState = state != null;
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
        query = new ViewModelProvider(this).get(FriendSearch.class);
        query.bind(sessionIdentity());
        more = findViewById(R.id.groupSearchMore);
        more.setOnClickListener(v -> {
            if (ready && query.hasMore() && !loading && !sending) loadPage(true);
        });
        RecyclerView list = findViewById(R.id.groupFriendRecycler);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new GroupPersonAdapter(state, accountId(), this::renderAction);
        adapter.setHost(this);
        if (chatId == 0) adapter.setOnUnfriend(this::confirmUnfriend);
        list.setAdapter(adapter);
        if (chatId > 0) {
            search.setHint(R.string.group_ui_find_friend_name);
            ((TextView) findViewById(R.id.groupFriendTitle)).setText(R.string.group_ui_add_member_title);
            ((TextView) findViewById(R.id.groupFriendSubtitle)).setText(null);
        } else {
            search.setInputType(android.text.InputType.TYPE_CLASS_PHONE);
        }
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (restoringState || sending) return;
                if (chatId > 0) {
                    if (ready) showResults();
                } else {
                    // Never send to recipients from an earlier search after the query changes.
                    request++;
                    query.reset(null);
                    loading = false;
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
            if (chatId == 0 && query.submitted(search.getText().toString().strip())) {
                outState.putBoolean(RESTORE_SEARCH, true);
                outState.putBoolean(RESTORE_RESULTS, ready);
            }
        }
        super.onSaveInstanceState(outState);
    }

    @Override
    protected void onRestoreInstanceState(@NonNull Bundle state) {
        super.onRestoreInstanceState(state);

        restoringState = false;

        if (adapter == null) return;

        if (!GroupPersonAdapter.canRestore(state, accountId())) {
            search.setText("");
            refresh();
            return;
        }

        if (chatId == 0 && state.getBoolean(RESTORE_SEARCH)) {
            String term = search.getText().toString().strip();
            if (state.getBoolean(RESTORE_RESULTS) && query.submitted(term)) {
                displayPage();
            } else {
                searchNow();
            }
            return;
        }

        refresh();
    }

    @Override
    protected void refresh() {
        if (sending || loading || restoringState) return;
        if (chatId > 0) {
            loadFriends();
            return;
        }
        String term = search.getText().toString().strip();
        if (term.isEmpty()) {
            loadFriends();
        } else if (ready) {
            searchNow();
        }
    }

    private void searchNow() {
        if (loading || sending) return;
        InputMethodManager keyboard = getSystemService(InputMethodManager.class);
        if (keyboard != null) keyboard.hideSoftInputFromWindow(search.getWindowToken(), 0);
        String term = search.getText().toString().strip();
        search.setError(null);
        if (chatId == 0 && !term.isEmpty()) {
            if (!FriendPhone.isComplete(term)) {
                search.setError(getString(R.string.auth_phone_invalid));
                return;
            }
            if (waiting()) return;
            query.reset(term);
            loadPage(false);
        } else {
            loadFriends();
        }
    }

    private boolean waiting() {
        int seconds = query.waitSeconds();
        if (seconds <= 0) return false;
        Toast.makeText(this, QuantityText.format(getResources(), R.plurals.group_invite_wait, seconds), Toast.LENGTH_LONG).show();
        return true;
    }

    private void loadPage(boolean append) {
        if (waiting()) return;
        int version = ++request;
        String path = query.path();
        loading = true;
        if (!append) {
            ready = false;
            showStatus(R.string.group_ui_searching);
        }
        renderAction();
        runWithError(() -> get(path), page -> {
            if (version != request) return;
            try {
                query.accept(page);
                displayPage();
            } catch (org.json.JSONException | java.io.IOException invalid) {
                pageFailed(append, invalid);
            }
        }, failure -> {
            if (version == request) pageFailed(append, failure);
        });
    }

    private void displayPage() {
        loading = false;
        adapter.submit(query.people(), accountId(), false, Set.of());
        ready = true;
        showResults();
        renderAction();
    }

    private void pageFailed(boolean append, Exception failure) {
        loading = false;
        query.failed = true;
        if (!append) showStatus(R.string.group_ui_contacts_failed);
        if (httpStatus(failure) == 429) {
            query.waitFor(retryAfterSeconds(failure));
            if (!waiting()) Toast.makeText(this, R.string.group_invite_retry, Toast.LENGTH_LONG).show();
        } else if (append) {
            Toast.makeText(this, R.string.group_ui_load_failed, Toast.LENGTH_LONG).show();
        }
        renderAction();
    }

    private void loadFriends() {
        int version = ++request;
        query.reset(null);
        loading = true;
        ready = false;
        if (chatId > 0) ((TextView) findViewById(R.id.groupFriendSubtitle)).setText(null);
        showStatus(R.string.group_ui_searching);
        renderAction();
        Set<Long> members = new HashSet<>();
        runWithError(() -> {
            String title = null;
            if (chatId > 0) {
                JSONObject detail = get("/groups/" + chatId);
                String role = viewerRole(detail, accountId());
                if (detail.getLong("conversationId") != chatId
                        || !GroupMemberPolicy.canAdd("ACTIVE".equals(detail.getString("status")), role)) return null;
                title = detail.getString("name");
                JSONArray rows = detail.getJSONArray("members");
                for (int i = 0; i < rows.length(); i++) members.add(rows.getJSONObject(i).getLong("userId"));
            }
            List<JSONObject> people = pages("/friends");
            return new Results(title, people);
        }, results -> {
            if (version != request) return;
            loading = false;
            if (results == null) {
                Toast.makeText(this, R.string.group_ui_permission_denied, Toast.LENGTH_LONG).show();
                finish();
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
        }, failure -> {
            if (version != request) return;
            loading = false;
            if (chatId > 0 && (httpStatus(failure) == 403 || httpStatus(failure) == 404)) {
                Toast.makeText(this, R.string.group_members_unavailable, Toast.LENGTH_LONG).show();
                finish();
                return;
            }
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
        renderCount();
    }

    private void renderCount() {
        if (adapter.full()) count.setText(R.string.group_ui_member_limit_reached);
        else count.setText(QuantityText.format(getResources(), R.plurals.group_ui_contact_count, adapter.getItemCount()));
    }

    private void renderAction() {
        if (ready && chatId > 0) renderCount();
        int size = ready ? adapter.selection().size() : 0;
        more.setVisibility(ready && query.hasMore() ? View.VISIBLE : View.GONE);
        more.setEnabled(!loading && !sending);
        more.setText(loading ? R.string.group_ui_searching
                : query.failed ? R.string.group_requests_retry : R.string.group_requests_more);
        search.setEnabled(!sending && (chatId == 0 || !loading));
        findViewById(R.id.groupSearchFriendButton).setEnabled(!loading && !sending);
        submit.setEnabled(!loading && !sending && size > 0);
        if (sending) submit.setText(chatId > 0 ? R.string.group_ui_adding_members : R.string.group_contact_processing);
        else submit.setText(getString(chatId > 0 ? R.string.group_ui_add_member_count : R.string.group_ui_request_count, size));
    }

    private void confirmUnfriend(long userId, String name) {
        if (!ready || loading || sending || chatId != 0 || userId <= 0 || userId == accountId()
                || (unfriendDialog != null && unfriendDialog.isShowing())) return;
        unfriendDialog = new AlertDialog.Builder(this)
                .setTitle(R.string.group_contact_remove)
                .setMessage(getString(R.string.group_contact_remove_confirm, name))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.group_contact_remove, (dialog, which) -> {
                    if (!ready || sending) return;
                    sending = true;
                    adapter.lock(true);
                    renderAction();
                    run(() -> {
                        try {
                            deleteNoContent("/friends/" + userId);
                            return R.string.group_contact_removed;
                        } catch (Exception failure) {
                            return contactError(failure);
                        }
                    }, this::finishUnfriend, () -> finishUnfriend(R.string.group_contact_uncertain));
                }).show();
    }

    private void finishUnfriend(int message) {
        sending = false;
        adapter.lock(false);
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        reconcileContacts();
    }

    private void reconcileContacts() {
        // Never leave stale recipients actionable if Retry-After blocks the refresh.
        ready = false;
        adapter.submit(List.of(), accountId(), false, Set.of());
        query.reset(null);
        showStatus(R.string.group_ui_contacts_failed);
        renderAction();
        searchNow();
    }

    @Override protected void onStop() {
        if (unfriendDialog != null) unfriendDialog.dismiss();
        super.onStop();
    }

    private void apply() {
        List<Long> selected = adapter.selection();
        if (!ready || loading || sending || selected.isEmpty()) return;
        sending = true;
        adapter.lock(true);
        renderAction();
        if (chatId > 0) {
            runWithError(() -> post("/groups/" + chatId + "/members",
                    new JSONObject().put("userIds", new JSONArray(selected))), response -> {
                if (response != null) {
                    recoverMembers(R.string.group_contact_uncertain);
                    return;
                }
                Toast.makeText(this, R.string.group_ui_members_added, Toast.LENGTH_SHORT).show();
                finish();
            }, failure -> recoverMembers(memberError(failure)));
            return;
        }
        run(() -> {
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
            String result = confirmed == selected.size() ? getString(R.string.group_ui_request_success)
                    : getResources().getQuantityString(R.plurals.group_ui_request_incomplete,
                            selected.size(), confirmed, selected.size());
            Toast.makeText(this, result, Toast.LENGTH_LONG).show();
            sending = false;
            adapter.lock(false);
            reconcileContacts();
        }, () -> {
            sending = false;
            adapter.lock(false);
            Toast.makeText(this, R.string.group_ui_request_failed, Toast.LENGTH_SHORT).show();
            reconcileContacts();
        });
    }

    private void recoverMembers(int message) {
        sending = false;
        adapter.lock(false);
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        refresh();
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
