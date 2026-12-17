package com.example.chatapp.group;

import android.content.Intent;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

public class GroupDetailActivity extends GroupActivity {
    private long id;
    private TextView status;
    private View content, add, leave;
    private boolean loading, leaving;

    @Override protected void showInitialScreen(Bundle state) {
        id = groupId();
        if (id <= 0) {
            finish();
            return;
        }
        screen(R.layout.group_activity_detail, R.string.group_ui_details_title);
        status = findViewById(R.id.toolbarSubtitle);
        content = findViewById(R.id.groupDetailContent);
        add = findViewById(R.id.groupDetailAddMemberButton);
        leave = findViewById(R.id.groupDetailLeaveButton);
        RecyclerView members = findViewById(R.id.groupDetailMembersRecycler);
        members.setLayoutManager(new LinearLayoutManager(this));
    }

    @Override protected void refresh() {
        if (loading || leaving) return;
        loading = true;
        content.setVisibility(View.GONE);
        status.setVisibility(View.VISIBLE);
        status.setText(R.string.group_ui_loading);
        status.setOnClickListener(null);
        run(() -> {
            JSONObject detail = get("/groups/" + id);
            if (detail.getLong("conversationId") != id || detail.isNull("name")
                    || detail.getString("name").isBlank()) throw new IOException("Invalid group");
            JSONArray members = detail.getJSONArray("members");
            for (int i = 0; i < members.length(); i++) {
                JSONObject member = members.getJSONObject(i);
                if (member.getLong("userId") == accountId() && !member.isNull("displayName")) return detail;
            }
            throw new IOException("Missing membership");
        }, this::render, () -> {
            loading = false;
            status.setText(R.string.group_ui_contacts_failed);
            status.setOnClickListener(view -> refresh());
        });
    }

    private void render(JSONObject detail) {
        loading = false;
        String name = detail.optString("name");
        JSONArray members = detail.optJSONArray("members");
        List<JSONObject> others = new ArrayList<>();
        String role = "";
        for (int i = 0; i < members.length(); i++) {
            JSONObject person = members.optJSONObject(i);
            if (person.optLong("userId") == accountId()) {
                role = person.optString("role");
                ((TextView) findViewById(R.id.groupDetailSelfName)).setText(
                        getString(R.string.group_ui_you, person.optString("displayName")));
                ((TextView) findViewById(R.id.groupDetailSelfRole)).setText(roleLabel(role));
            } else {
                others.add(person);
            }
        }
        ((TextView) findViewById(R.id.groupDetailName)).setText(name);
        ((TextView) findViewById(R.id.groupDetailCount)).setText(getString(R.string.group_ui_members_count, members.length()));
        ((RecyclerView) findViewById(R.id.groupDetailMembersRecycler)).setAdapter(new Members(others));
        boolean active = "ACTIVE".equals(detail.optString("status"));
        boolean manager = "OWNER".equals(role) || "ADMIN".equals(role);
        add.setVisibility(active && manager ? View.VISIBLE : View.GONE);
        add.setOnClickListener(view -> startActivity(new Intent(this, GroupAddFriendActivity.class)
                .putExtra(CHAT_ID, Long.toString(id))));
        findViewById(R.id.groupDetailInviteButton).setOnClickListener(view -> {
            Intent share = new Intent(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, getString(R.string.group_ui_share_message, name));
            startActivity(Intent.createChooser(share, getString(R.string.group_ui_share_chooser)));
        });
        boolean transferRequired = "OWNER".equals(role) && !others.isEmpty();
        leave.setEnabled(active);
        leave.setOnClickListener(view -> {
            if (transferRequired) {
                Toast.makeText(this, R.string.group_ui_owner_leave_restricted, Toast.LENGTH_LONG).show();
                return;
            }
            new AlertDialog.Builder(this).setTitle(getString(R.string.group_ui_leave_title, name))
                    .setMessage(R.string.group_ui_leave_message)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.group_ui_leave, (dialog, which) -> leaveGroup()).show();
        });
        status.setVisibility(View.GONE);
        content.setVisibility(View.VISIBLE);
    }

    private void leaveGroup() {
        if (leaving) return;
        leaving = true;
        leave.setEnabled(false);
        add.setEnabled(false);
        run(() -> post("/groups/" + id + "/leave", new JSONObject()), ignored -> finish(), () -> {
            leaving = false;
            leave.setEnabled(true);
            add.setEnabled(true);
            Toast.makeText(this, R.string.group_ui_leave_failed, Toast.LENGTH_SHORT).show();
            refresh();
        });
    }

    private String roleLabel(String role) {
        switch (role) {
            case "OWNER": return getString(R.string.group_ui_role_owner);
            case "ADMIN": return getString(R.string.group_ui_role_admin);
            case "MEMBER": return getString(R.string.group_ui_role_member);
            default: return "";
        }
    }

    private final class Members extends RecyclerView.Adapter<MemberRow> {
        private final List<JSONObject> people;
        Members(List<JSONObject> people) { this.people = people; }

        @NonNull @Override public MemberRow onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new MemberRow(LayoutInflater.from(parent.getContext()).inflate(R.layout.group_item_person, parent, false));
        }

        @Override public void onBindViewHolder(@NonNull MemberRow row, int position) {
            JSONObject person = people.get(position);
            row.name.setText(person.isNull("displayName") ? "" : person.optString("displayName"));
            row.role.setText(roleLabel(person.optString("role")));
        }

        @Override public int getItemCount() { return people.size(); }
    }

    private static final class MemberRow extends RecyclerView.ViewHolder {
        final TextView name, role;
        MemberRow(View row) {
            super(row);
            name = row.findViewById(R.id.groupPersonName);
            role = row.findViewById(R.id.groupPersonHandle);
            row.findViewById(R.id.groupPersonCheck).setVisibility(View.GONE);
            ((ImageView) row.findViewById(R.id.groupPersonAvatar)).setImageResource(R.drawable.lucide_user);
        }
    }
}
