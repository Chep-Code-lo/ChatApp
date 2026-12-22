package com.example.chatapp.group;

import android.content.res.ColorStateList;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.textfield.TextInputLayout;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

public class GroupCreateActivity extends GroupActivity {
    @Override GroupEventRouter.Screen eventScreen() {
        return GroupEventRouter.Screen.CREATE;
    }

    private GroupPersonAdapter adapter;
    private EditText nameInput, search;
    private TextInputLayout nameLayout;
    private ChipGroup chips;
    private TextView empty;
    private MaterialButton submit;
    private boolean loading, ready, creating;

    @Override protected void showInitialScreen(Bundle state) {
        screen(R.layout.group_activity_create, R.string.group_ui_create);
        nameInput = findViewById(R.id.groupNameInput);
        nameLayout = findViewById(R.id.groupNameLayout);
        nameLayout.setLengthCounter(value -> Character.codePointCount(value, 0, value.length()));
        search = findViewById(R.id.groupCreateSearchInput);
        search.setHint(R.string.group_ui_find_friend_name);
        chips = findViewById(R.id.groupSelectedChips);
        empty = findViewById(R.id.groupCreateEmpty);
        submit = findViewById(R.id.groupCreateSubmitButton);
        RecyclerView list = findViewById(R.id.groupMembersRecycler);
        list.setLayoutManager(new LinearLayoutManager(this));
        adapter = new GroupPersonAdapter(state, accountId(), this::renderSelection);
        adapter.setHost(this);
        list.setAdapter(adapter);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { filter(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        nameInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { nameLayout.setError(null); updateSubmit(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        submit.setEnabled(false);
        submit.setOnClickListener(view -> create());
        empty.setOnClickListener(view -> refresh());
    }

    @Override protected void onSaveInstanceState(@NonNull Bundle outState) {
        if (adapter != null && !creating) adapter.save(outState, accountId());
        super.onSaveInstanceState(outState);
    }

    @Override protected void onRestoreInstanceState(@NonNull Bundle state) {
        super.onRestoreInstanceState(state);
        if (adapter != null && !GroupPersonAdapter.canRestore(state, accountId())) {
            nameInput.setText("");
            search.setText("");
        }
    }

    @Override protected void refresh() {
        if (loading || creating) return;
        loading = true;
        ready = false;
        submit.setEnabled(false);
        adapter.lock(true);
        chips.removeAllViews();
        ((TextView) findViewById(R.id.groupSelectedCount)).setText(null);
        submit.setText(R.string.group_ui_create);
        findViewById(R.id.groupMembersRecycler).setVisibility(View.INVISIBLE);
        empty.setText(R.string.group_ui_loading);
        empty.setVisibility(View.VISIBLE);
        run(() -> pages("/friends"), contacts -> {
            loading = false;
            ready = true;
            adapter.submit(contacts, accountId(), true, Set.of());
            adapter.lock(false);
            findViewById(R.id.groupMembersRecycler).setVisibility(View.VISIBLE);
            renderSelection();
            filter();
        }, () -> {
            loading = false;
            empty.setText(R.string.group_ui_contacts_failed);
        });
    }

    private void filter() {
        if (!ready) return;
        adapter.filter(search.getText().toString());
        empty.setText(R.string.group_ui_no_user_results);
        empty.setVisibility(adapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
    }

    private void updateSubmit() {
        int friends = adapter.selection().size();
        submit.setEnabled(ready && !creating && friends >= 2 && friends < GroupPersonAdapter.MAX_MEMBERS
                && GroupNameEditor.valid(nameInput.getText().toString().strip()));
    }

    private void renderSelection() {
        List<Long> selected = adapter.selection();
        int friends = selected.size();
        String summary = getString(R.string.group_people_total, friends, friends + 1);
        if (adapter.full()) summary += "\n" + getString(R.string.group_ui_member_limit_reached);
        if (friends < 2) summary += "\n" + getString(R.string.group_people_needed, 2 - friends);
        ((TextView) findViewById(R.id.groupSelectedCount)).setText(summary);
        submit.setText(R.string.group_ui_create);
        updateSubmit();
        chips.removeAllViews();
        for (long id : selected) {
            String name = adapter.name(id);
            Chip chip = new Chip(this);
            chip.setText(name);
            chip.setTextAppearance(R.style.Text_Luma_Label13);
            chip.setTextColor(ContextCompat.getColor(this, R.color.luma_accent_text));
            chip.setChipBackgroundColor(ColorStateList.valueOf(ContextCompat.getColor(this, R.color.luma_tint)));
            chip.setChipStrokeWidth(0);
            chip.setCloseIconResource(R.drawable.lucide_x);
            chip.setCloseIconVisible(true);
            chip.setCloseIconTint(ColorStateList.valueOf(ContextCompat.getColor(this, R.color.luma_accent_text)));
            chip.setCloseIconContentDescription(getString(R.string.group_ui_remove_person, name));
            chip.setOnCloseIconClickListener(view -> adapter.remove(id));
            chips.addView(chip);
        }
    }

    private void create() {
        if (!ready || creating) return;
        String name = nameInput.getText().toString().strip();
        if (!GroupNameEditor.valid(name)) {
            nameLayout.setError(getString(R.string.group_ui_invalid_name));
            nameInput.requestFocus();
            return;
        }
        List<Long> selected = adapter.selection();
        if (selected.size() >= GroupPersonAdapter.MAX_MEMBERS) {
            Toast.makeText(this, R.string.group_ui_member_limit_reached, Toast.LENGTH_SHORT).show();
            return;
        }
        if (selected.size() < 2) {
            Toast.makeText(this, R.string.group_ui_pick_two, Toast.LENGTH_SHORT).show();
            return;
        }
        creating = true;
        adapter.lock(true);
        nameInput.setEnabled(false);
        submit.setEnabled(false);
        submit.setText(R.string.group_ui_creating);
        run(() -> {
            JSONObject body = new JSONObject().put("name", name).put("memberIds", new JSONArray(selected));
            long id = post("/groups", body).getLong("conversationId");
            if (id <= 0) throw new IllegalStateException("Missing group ID");
            return id;
        }, id -> {
            startActivity(GroupConversationActivity.intent(this, id));
            finish();
        }, () -> {
            creating = false;
            adapter.lock(false);
            nameInput.setEnabled(true);
            renderSelection();
            Toast.makeText(this, R.string.group_ui_create_failed, Toast.LENGTH_SHORT).show();
        });
    }
}
