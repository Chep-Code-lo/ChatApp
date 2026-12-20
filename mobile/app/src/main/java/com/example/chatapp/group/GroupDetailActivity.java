package com.example.chatapp.group;

import android.content.Context;
import android.content.Intent;
import android.graphics.ImageDecoder;
import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.example.chatapp.core.utils.QuantityText;
import com.example.chatapp.media.MediaPickerDialog;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

public class GroupDetailActivity extends GroupActivity {
    public static Intent intent(Context context, long conversationId) {
        return new Intent(context, GroupDetailActivity.class)
                .putExtra(CHAT_ID, Long.toString(conversationId));
    }

    @Override GroupEventRouter.Screen eventScreen() {
        return GroupEventRouter.Screen.DETAIL;
    }

    private long id;
    private TextView status;
    private View content, add, leave;
    private boolean loading, leaving, updatingMember;
    private AlertDialog confirmation;
    private PendingInvite pending;
    private JSONArray activeInvites;
    private boolean canManage;
    private long avatarId;
    private Runnable changePhoto;
    private String nameDraft;

    @Override protected void showInitialScreen(Bundle state) {
        id = groupId();
        if (id <= 0) {
            finish();
            return;
        }
        screen(R.layout.group_activity_detail, R.string.group_ui_details_title);
        changePhoto = MediaPickerDialog.bindGroupPhoto(this, sessionIdentity(),
                accountId(), id, mediaFiles(), upload -> {
                    if (upload.accountId != accountId() || upload.conversationId != id || !"IMAGE".equals(upload.type)) return;
                    // The server checks current membership and role again when applying the uploaded file.
                    applyUploadedPhoto(upload.fileId);
                });
        pending = new ViewModelProvider(this).get(PendingInvite.class);
        pending.bind(sessionIdentity(), id);
        status = findViewById(R.id.toolbarSubtitle);
        content = findViewById(R.id.groupDetailContent);
        add = findViewById(R.id.groupDetailAddMemberButton);
        leave = findViewById(R.id.groupDetailLeaveButton);
        RecyclerView members = findViewById(R.id.groupDetailMembersRecycler);
        members.setLayoutManager(new LinearLayoutManager(this));
        pending.completed.observe(this, ignored -> {
            if (!isFinishing() && sessionIdentity() != null) refresh();
        });
    }

    @Override protected void refresh() {
        if (loading || leaving || updatingMember) return;
        if (pending.running()) {
            showProcessing();
            return;
        }
        Exception creationError = pending.takeFailure();
        if (creationError != null) {
            inviteFailure(creationError);
            return;
        }
        hideConfirmation();
        activeInvites = null;
        loading = true;
        content.setVisibility(View.GONE);
        status.setVisibility(View.VISIBLE);
        status.setText(R.string.group_ui_loading);
        status.setOnClickListener(null);
        runWithError(() -> {
            JSONObject detail = get("/groups/" + id);
            if (detail.getLong("conversationId") != id || detail.isNull("name")
                    || detail.getString("name").isBlank()) throw new IOException("Invalid group");
            JSONArray members = detail.getJSONArray("members");
            for (int i = 0; i < members.length(); i++) {
                JSONObject member = members.getJSONObject(i);
                if (member.getLong("userId") == accountId() && !member.isNull("displayName")) return detail;
            }
            return null;
        }, detail -> {
            if (detail == null) closeUnavailable();
            else render(detail);
        }, failure -> {
            loading = false;
            if (httpStatus(failure) == 403 || httpStatus(failure) == 404) {
                closeUnavailable();
                return;
            }
            status.setText(R.string.group_ui_contacts_failed);
            status.setOnClickListener(view -> refresh());
        });
    }

    private void closeUnavailable() {
        pending.clear();
        content.setVisibility(View.GONE);
        Toast.makeText(this, R.string.group_members_unavailable, Toast.LENGTH_LONG).show();
        finish();
    }

    @Override protected void onStop() {
        hideConfirmation();
        super.onStop();
    }

    private void hideConfirmation() {
        if (confirmation != null) {
            confirmation.setOnDismissListener(null);
            confirmation.dismiss();
            confirmation = null;
        }
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        showPendingInvite();
    }

    private void showPendingInvite() {
        if (pending == null || loading || pending.running() || isFinishing() || sessionIdentity() == null
                || content.getVisibility() != View.VISIBLE
                || !getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)
                || (confirmation != null && confirmation.isShowing())) return;
        JSONObject result = pending.verified(canManage, activeInvites, accountId());
        if (result == null) return;
        confirmation = InviteDialogs.created(this, result.optLong("inviteId"),
                GroupInvite.localExpiry(result.optString("expiresAt")), result.optString("inviteToken"),
                pending::clear);
        confirmation.setOnDismissListener(d -> {
            if (confirmation == d) confirmation = null;
        });
    }

    private void render(JSONObject detail) {
        loading = false;
        String name = detail.optString("name");
        JSONArray members = detail.optJSONArray("members");
        List<JSONObject> others = new ArrayList<>();
        String role = viewerRole(detail, accountId());
        for (int i = 0; i < members.length(); i++) {
            JSONObject person = members.optJSONObject(i);
            if (person.optLong("userId") == accountId()) {
                ((TextView) findViewById(R.id.groupDetailSelfName)).setText(
                        getString(R.string.group_ui_you, person.optString("displayName")));
                ((TextView) findViewById(R.id.groupDetailSelfRole)).setText(roleLabel(role));
            } else {
                others.add(person);
            }
        }
        ((TextView) findViewById(R.id.groupDetailName)).setText(name);
        ((TextView) findViewById(R.id.groupDetailCount)).setText(QuantityText.format(getResources(), R.plurals.group_ui_members_count, members.length()));
        boolean active = "ACTIVE".equals(detail.optString("status"));
        boolean manager = GroupMemberPolicy.canAdd(active, role);
        canManage = manager;
        activeInvites = detail.optJSONArray("inviteLinks");
        showAvatar(detail.optLong("avatarFileId", 0));
        bindGroupActions(name, manager);
        ((RecyclerView) findViewById(R.id.groupDetailMembersRecycler))
                .setAdapter(new Members(others, active, role, name));
        TextView invite = findViewById(R.id.groupDetailInviteButton);
        invite.setText(R.string.group_invites);
        invite.setVisibility(manager ? View.VISIBLE : View.GONE);
        invite.setOnClickListener(manager ? v -> manageInvites(detail.optJSONArray("inviteLinks")) : null);
        boolean transferRequired = "OWNER".equals(role) && !others.isEmpty();
        leave.setEnabled(active);
        leave.setOnClickListener(view -> {
            if (transferRequired) {
                Toast.makeText(this, R.string.group_role_leave_hint, Toast.LENGTH_LONG).show();
                return;
            }
            confirmation = new AlertDialog.Builder(this).setTitle(getString(R.string.group_ui_leave_title, name))
                    .setMessage(R.string.group_ui_leave_message)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.group_ui_leave, (dialog, which) -> leaveGroup()).show();
        });
        status.setVisibility(View.GONE);
        content.setVisibility(View.VISIBLE);
        showPendingInvite();
    }

    private void manageInvites(JSONArray links) {
        if (loading || leaving || updatingMember || (confirmation != null && confirmation.isShowing())) return;
        List<String> labels = new ArrayList<>();
        List<Long> ids = new ArrayList<>();
        try {
            if (links == null) throw new IllegalArgumentException("Missing invite list");
            for (int i = 0; i < links.length(); i++) {
                JSONObject link = links.getJSONObject(i);
                long inviteId = link.getLong("inviteId");
                long creator = link.getLong("createdBy");
                if (inviteId <= 0 || creator <= 0) throw new IllegalArgumentException("Invalid invite");
                ids.add(inviteId);
                labels.add(getString(R.string.group_invite_row, inviteId, creator,
                        GroupInvite.localExpiry(link.getString("expiresAt"))));
            }
        } catch (org.json.JSONException | java.time.DateTimeException | IllegalArgumentException malformed) {
            Toast.makeText(this, R.string.group_ui_load_failed, Toast.LENGTH_LONG).show();
            refresh();
            return;
        }
        AlertDialog.Builder dialog = new AlertDialog.Builder(this)
                .setTitle(R.string.group_invites)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.group_invite_create, (d, which) ->
                        confirmation = InviteDialogs.input(this, true, this::createInvite));
        if (ids.isEmpty()) dialog.setMessage(R.string.group_invite_empty);
        else dialog.setItems(labels.toArray(new String[0]), (d, index) -> confirmRevoke(ids.get(index)));
        confirmation = dialog.show();
    }

    private void createInvite(String input) {
        int hours = GroupInvite.hours(input);
        if (hours == 0 || loading || leaving || updatingMember) return;
        if (pending.running() || sessionIdentity() == null) return;
        try {
            pending.create(retainedPost("/groups/" + id + "/invite-links",
                    new JSONObject().put("expiresInHours", hours)));
            showProcessing();
        } catch (org.json.JSONException malformed) {
            inviteFailure(malformed);
        }
    }

    private void showProcessing() {
        content.setVisibility(View.GONE);
        status.setVisibility(View.VISIBLE);
        status.setText(R.string.group_contact_processing);
    }

    private void confirmRevoke(long inviteId) {
        confirmation = new AlertDialog.Builder(this).setTitle(R.string.group_invite_revoke)
                .setMessage(getString(R.string.group_invite_revoke_text, inviteId))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.group_invite_revoke, (dialog, which) -> {
                    if (loading || leaving || updatingMember) return;
                    updatingMember = true;
                    content.setVisibility(View.GONE);
                    status.setVisibility(View.VISIBLE);
                    status.setText(R.string.group_contact_processing);
                    runWithError(() -> {
                        deleteNoContent("/groups/" + id + "/invite-links/" + inviteId);
                        return R.string.group_invite_revoked;
                    }, this::finishMemberUpdate, this::inviteFailure);
                }).show();
    }

    private void inviteFailure(Exception failure) {
        switch (httpStatus(failure)) {
            case 403: finishMemberUpdate(R.string.group_edit_denied); break;
            case 404: finishMemberUpdate(R.string.group_invite_expired); break;
            case 409: finishMemberUpdate(memberError(failure)); break;
            case 429: finishMemberUpdate(R.string.group_invite_retry); break;
            default: finishMemberUpdate(R.string.group_invite_uncertain);
        }
    }

    private void showAvatar(long fileId) {
        avatarId = fileId;
        ImageView avatar = findViewById(R.id.groupDetailAvatar);
        int inset = Math.round(19 * getResources().getDisplayMetrics().density);
        avatar.setPadding(inset, inset, inset, inset);
        avatar.setImageTintList(getColorStateList(R.color.luma_on_accent));
        avatar.setImageResource(R.drawable.lucide_users);
        if (fileId <= 0) return;
        int edge = Math.round(76 * getResources().getDisplayMetrics().density);
        run(() -> ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(imageThumbnail(fileId))),
                (decoder, info, source) -> {
                    int width = info.getSize().getWidth(), height = info.getSize().getHeight();
                    double scale = Math.min(1d, (double) edge / Math.max(width, height));
                    decoder.setTargetSize(Math.max(1, (int) (width * scale)), Math.max(1, (int) (height * scale)));
                }), bitmap -> {
            if (avatarId != fileId || loading) return;
            avatar.setPadding(0, 0, 0, 0);
            avatar.setImageTintList(null);
            avatar.setImageBitmap(bitmap);
        }, () -> { /* Thumbnail generation may still be pending. Keep the placeholder. */ });
    }

    private void applyUploadedPhoto(String fileId) {
        updatingMember = true;
        showProcessing();
        runWithError(() -> {
            JSONObject detail = putShared("/groups/" + id + "/avatar", new JSONObject().put("fileId", fileId));
            if (detail == null || detail.getLong("conversationId") != id
                    || !fileId.equals(detail.getString("avatarFileId"))) throw new IOException("Unexpected group photo");
            return R.string.group_avatar_saved;
        }, this::finishMemberUpdate, error -> finishMemberUpdate(httpStatus(error) == 403
                ? R.string.group_edit_denied : R.string.group_edit_uncertain));
    }

    private void bindGroupActions(String name, boolean manager) {
        findViewById(R.id.groupEditActions).setVisibility(manager ? View.VISIBLE : View.GONE);
        View rename = findViewById(R.id.groupRenameButton);
        View change = findViewById(R.id.groupChangePhotoButton);
        View delete = findViewById(R.id.groupDeletePhotoButton);
        delete.setVisibility(manager && avatarId > 0 ? View.VISIBLE : View.GONE);
        add.setVisibility(manager ? View.VISIBLE : View.GONE);
        bindAction(rename, manager, () -> rename(name));
        bindAction(change, manager, changePhoto);
        bindAction(findViewById(R.id.groupDetailAvatar), manager, changePhoto);
        bindAction(findViewById(R.id.groupDetailName), manager, () -> rename(name));
        bindAction(delete, manager && avatarId > 0, () -> confirmDeleteAvatar(name));
        bindAction(add, manager, () -> startActivity(new Intent(this, GroupAddFriendActivity.class)
                .putExtra(CHAT_ID, Long.toString(id)).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)));
    }

    private void bindAction(View target, boolean allowed, Runnable action) {
        target.setOnClickListener(allowed ? v -> {
            if (canManage && !loading && !leaving && !updatingMember && sessionIdentity() != null
                    && (confirmation == null || !confirmation.isShowing())) action.run();
        } : null);
        target.setClickable(allowed);
        target.setFocusable(allowed);
    }

    private void rename(String name) {
        confirmation = GroupNameEditor.show(this, name, nameDraft, next -> {
            nameDraft = next;
            updateInfo(() -> {
                JSONObject result = patchShared("/groups/" + id, new JSONObject().put("name", next));
                if (result == null || result.getLong("conversationId") != id
                        || !next.equals(result.getString("name"))) throw new IOException("Unexpected group name");
                return R.string.group_rename_saved;
            });
        });
    }

    private void confirmDeleteAvatar(String name) {
        confirmation = new AlertDialog.Builder(this)
                .setTitle(R.string.group_delete_avatar)
                .setMessage(getString(R.string.group_delete_avatar_confirm, name))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.group_delete_avatar, (dialog, button) -> updateInfo(() -> {
                    deleteNoContent("/groups/" + id + "/avatar");
                    return R.string.group_avatar_deleted;
                })).show();
    }

    private void updateInfo(Work<Integer> operation) {
        if (loading || leaving || updatingMember) return;
        updatingMember = true;
        content.setVisibility(View.GONE);
        status.setVisibility(View.VISIBLE);
        status.setText(R.string.group_contact_processing);
        runWithError(operation, message -> {
            if (message == R.string.group_rename_saved) nameDraft = null;
            finishMemberUpdate(message);
        }, failure -> {
            int code = httpStatus(failure);
            finishMemberUpdate(code == 403 ? R.string.group_edit_denied
                    : code == 404 || code == 409 ? memberError(failure) : R.string.group_edit_uncertain);
        });
    }

    private void leaveGroup() {
        if (leaving || loading || updatingMember) return;
        leaving = true;
        leave.setEnabled(false);
        add.setEnabled(false);
        runWithError(() -> post("/groups/" + id + "/leave", new JSONObject()), ignored -> finish(), failure -> {
            leaving = false;
            leave.setEnabled(true);
            add.setEnabled(true);
            Toast.makeText(this, "OWNER_MUST_TRANSFER".equals(apiErrorCode(failure))
                    ? R.string.group_role_leave_hint : R.string.group_ui_leave_failed, Toast.LENGTH_LONG).show();
            refresh();
        });
    }

    private void manageRole(long target, String person, String currentRole, String groupName) {
        if (loading || leaving || updatingMember || (confirmation != null && confirmation.isShowing())) return;
        GroupRoleChange toggle = "ADMIN".equals(currentRole) ? GroupRoleChange.DEMOTE : GroupRoleChange.PROMOTE;
        String[] options = { getString(toggle.label), getString(R.string.group_transfer) };
        confirmation = new AlertDialog.Builder(this).setTitle(person)
                .setItems(options, (dialog, which) -> {
                    GroupRoleChange change = which == 0 ? toggle : GroupRoleChange.TRANSFER;
                    confirmation = new AlertDialog.Builder(this)
                            .setTitle(change.label)
                            .setMessage(getString(change.message, person, groupName))
                            .setNegativeButton(android.R.string.cancel, null)
                            .setPositiveButton(change.label, (d, button) -> changeRole(target, change))
                            .show();
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void changeRole(long target, GroupRoleChange change) {
        if (loading || leaving || updatingMember) return;
        updatingMember = true;
        content.setVisibility(View.GONE);
        status.setVisibility(View.VISIBLE);
        status.setText(R.string.group_contact_processing);
        long me = accountId();
        runWithError(() -> {
            String path = change.path(id, target);
            JSONObject body = change.body(target);
            JSONObject result = change == GroupRoleChange.TRANSFER
                    ? post(path, body) : patchShared(path, body);
            if (!change.confirmed(result, id, me, target)) return R.string.group_contact_uncertain;
            return change == GroupRoleChange.TRANSFER ? R.string.group_transfer_saved : R.string.group_role_saved;
        }, this::finishMemberUpdate, failure -> {
            int code = httpStatus(failure);
            finishMemberUpdate(code == 403 ? R.string.group_role_denied
                    : code == 400 ? R.string.group_members_changed : memberError(failure));
        });
    }

    private void confirmRemoval(long target, String person, String groupName) {
        if (loading || leaving || updatingMember || (confirmation != null && confirmation.isShowing())) return;
        confirmation = new AlertDialog.Builder(this)
                .setTitle(getString(R.string.group_ui_remove_member_title, person))
                .setMessage(getString(R.string.group_ui_remove_member_message, groupName))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.group_ui_remove_member, (dialog, which) -> {
                    if (loading || leaving || updatingMember) return;
                    updatingMember = true;
                    content.setVisibility(View.GONE);
                    status.setVisibility(View.VISIBLE);
                    status.setText(R.string.group_ui_removing_member);
                    runWithError(() -> {
                        deleteNoContent("/groups/" + id + "/members/" + target);
                        return R.string.group_ui_remove_member_success;
                    }, this::finishMemberUpdate, failure -> finishMemberUpdate(memberError(failure)));
                }).show();
    }

    private void finishMemberUpdate(int message) {
        updatingMember = false;
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        refresh();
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
        private final boolean active;
        private final String viewerRole, groupName;
        Members(List<JSONObject> people, boolean active, String viewerRole, String groupName) {
            this.people = people;
            this.active = active;
            this.viewerRole = viewerRole;
            this.groupName = groupName;
        }

        @NonNull @Override public MemberRow onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            return new MemberRow(LayoutInflater.from(parent.getContext()).inflate(R.layout.group_item_person, parent, false));
        }

        @Override public void onBindViewHolder(@NonNull MemberRow row, int position) {
            JSONObject person = people.get(position);
            row.name.setText(person.isNull("displayName") ? "" : person.optString("displayName"));
            long target = person.optLong("userId");
            String name = row.name.getText().toString();
            bindPersonAvatar(row.itemView.findViewById(R.id.groupPersonAvatar), name,
                    person.optLong("avatarFileId"), target);
            String currentRole = person.optString("role");
            boolean manageable = !name.isBlank() && GroupMemberPolicy.canManageRole(
                    active, accountId(), viewerRole, target, currentRole);
            String label = roleLabel(currentRole);
            row.role.setText(manageable ? getString(R.string.group_manage_role, label) : label);
            row.itemView.setOnClickListener(manageable ? view -> {
                int index = row.getBindingAdapterPosition();
                if (index != RecyclerView.NO_POSITION && people.get(index) == person) {
                    manageRole(target, name, currentRole, groupName);
                }
            } : null);
            row.itemView.setClickable(manageable);
            boolean allowed = !name.isBlank() && GroupMemberPolicy.canRemove(
                    active, accountId(), viewerRole, target, person.optString("role"));
            row.remove.setVisibility(allowed ? View.VISIBLE : View.GONE);
            row.remove.setContentDescription(getString(R.string.group_ui_remove_member_accessibility, name));
            row.remove.setOnClickListener(allowed ? view -> {
                int index = row.getBindingAdapterPosition();
                if (index != RecyclerView.NO_POSITION && people.get(index) == person) {
                    confirmRemoval(target, name, groupName);
                }
            } : null);
        }

        @Override public int getItemCount() { return people.size(); }
    }

    private static final class MemberRow extends RecyclerView.ViewHolder {
        final TextView name, role;
        final View remove;
        MemberRow(View row) {
            super(row);
            name = row.findViewById(R.id.groupPersonName);
            role = row.findViewById(R.id.groupPersonHandle);
            remove = row.findViewById(R.id.groupPersonRemoveButton);
            row.findViewById(R.id.groupPersonCheck).setVisibility(View.GONE);

        }
    }
}
