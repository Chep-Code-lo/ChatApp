package com.example.chatapp.chat;

import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.appcompat.view.ContextThemeWrapper;
import androidx.appcompat.widget.PopupMenu;
import androidx.lifecycle.Lifecycle;
import com.example.chatapp.R;
import com.example.chatapp.core.utils.QuantityText;
import com.example.chatapp.core.push.PushCoordinator;
import com.example.chatapp.group.GroupAddFriendActivity;
import com.example.chatapp.group.GroupCreateActivity;
import com.example.chatapp.group.GroupFriendRequestsActivity;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONException;
import org.json.JSONObject;

public final class ChatListActivity extends ChatDirectoryActivity {
    private boolean checkingTap;
    private SharedPreferences favorites;
    private int filter = R.id.filterAll;

    private boolean loadingFriends, reloadFriends;

    @Override protected void onStart() {
        super.onStart();
        loadFriends();
        checkActivity();
    }

    @Override void onChatConnected() {
        super.onChatConnected();
        loadFriends();
        checkActivity();
    }

    @Override protected void onChatEvent(String type, JSONObject data) {
        if (type != null && type.startsWith("friend.request.")) checkActivity();
        if (friendsChanged(type, data)) loadFriends();
        else super.onChatEvent(type, data);
    }

    private void checkActivity() {
        if (!foreground) return;
        run(() -> get("/friend-activity?limit=1").getJSONArray("items").optJSONObject(0), item -> {
            String seen = getSharedPreferences("social.seen", MODE_PRIVATE).getString(Long.toString(accountId()), "");
            boolean unread = item != null && !seen.equals(GroupFriendRequestsActivity.marker(item));
            findViewById(R.id.socialBell).setStateDescription(getString(unread ? R.string.social_new : R.string.social_seen));
            findViewById(R.id.socialDot).setVisibility(unread ? View.VISIBLE : View.GONE);
        }, () -> { });
    }

    private void loadFriends() {
        if (!foreground) return;
        if (loadingFriends) {
            reloadFriends = true;
            return;
        }
        loadingFriends = true;
        run(() -> new ChatDirectoryPage(ChatDirectoryQuery.Source.USERS,
                get("/friends?limit=16"), this::messagePreview).rows, this::friendsLoaded,
                () -> friendsLoaded(List.of()));
    }

    private void friendsLoaded(List<ConversationRow> rows) {
        loadingFriends = false;
        if (reloadFriends) {
            reloadFriends = false;
            loadFriends();
        } else if (foreground) showFriends(rows);
    }

    private void showFriends(List<ConversationRow> rows) {
        LinearLayout strip = findViewById(R.id.contactStrip);
        strip.removeAllViews();
        View add = getLayoutInflater().inflate(R.layout.chat_item_contact, strip, false);
        ImageView icon = add.findViewById(R.id.chatContactAvatar);
        icon.setBackgroundResource(R.drawable.chat_add_contact);
        icon.setImageResource(R.drawable.lucide_plus);
        icon.setScaleType(ImageView.ScaleType.CENTER);
        icon.setColorFilter(getColor(R.color.luma_text));
        icon.setContentDescription(null);
        ((TextView) add.findViewById(R.id.chatContactName)).setText(R.string.quick_friend);
        add.setOnClickListener(v -> startActivity(new Intent(this, GroupAddFriendActivity.class)));
        strip.addView(add);
        for (ConversationRow friend : rows) {
            View item = getLayoutInflater().inflate(R.layout.chat_item_contact, strip, false);
            bindPersonAvatar(item.findViewById(R.id.chatContactAvatar), friend.title, friend.avatarId, friend.id);
            ((TextView) item.findViewById(R.id.chatContactName)).setText(friend.title);
            item.setOnClickListener(v -> openEntry(friend));
            strip.addView(item);
        }
    }

    @Override protected void onSaveInstanceState(@NonNull Bundle state) {
        state.putInt("directory.filter", filter);
        super.onSaveInstanceState(state);
    }

    private void selectFilter(int selected) {
        filter = selected;
        LinearLayout filters = findViewById(R.id.chatFilters);
        for (int i = 0; i < filters.getChildCount(); i++) {
            View chip = filters.getChildAt(i);
            chip.setSelected(chip.getId() == selected);
        }
        ((TextView) findViewById(R.id.emptyLabel)).setText(selected == R.id.filterFavorites
                ? R.string.favorites_empty : selected == R.id.filterAll
                ? R.string.chat_empty_title : R.string.filter_empty);
        TextView action = findViewById(R.id.emptyAction);
        action.setText(selected == R.id.filterGroup ? R.string.group_ui_create : R.string.chat_begin);
        action.setOnClickListener(v -> startActivity(selected == R.id.filterGroup
                ? new Intent(this, GroupCreateActivity.class) : ChatSearchActivity.people(this)));
    }

    @Override List<ConversationRow> visibleRows(List<ConversationRow> rows, boolean complete) {
        TextView badge = findViewById(R.id.navUnread);
        long unread = 0;
        for (ConversationRow row : rows) unread += row.unread;
        // A partial page cannot establish a total for the entire account.
        boolean known = complete && unread > 0;
        badge.setVisibility(known ? View.VISIBLE : View.GONE);
        badge.setText(known ? ConversationRow.badge(unread) : null);
        findViewById(R.id.navChat).setStateDescription(known ? QuantityText.format(getResources(), R.plurals.chat_unread_count, unread) : null);
        if (filter == R.id.filterAll) return rows;
        List<ConversationRow> result = new ArrayList<>();
        for (ConversationRow row : rows) {
            if ((filter == R.id.filterDirect && row.type == ConversationRow.Type.DIRECT)
                    || (filter == R.id.filterGroup && row.type == ConversationRow.Type.GROUP)
                    || (filter == R.id.filterFavorites && favorites.contains(row.key))) result.add(row);
        }
        return result;
    }

    @Override boolean canPageManually() { return filter != R.id.filterFavorites; }

    @Override boolean needsFilteredPage(List<ConversationRow> rows) {
        if (filter == R.id.filterFavorites) return rows.size() < favorites.getAll().size();
        return filter != R.id.filterAll && rows.isEmpty();
    }

    @Override void holdRow(ConversationRow row) {
        boolean saved = favorites.contains(row.key);
        new com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(row.title)
                .setPositiveButton(saved ? R.string.favorite_remove : R.string.favorite_add, (dialog, which) -> {
                    if (sessionIdentity() == null) return;
                    if (saved) favorites.edit().remove(row.key).apply();
                    else favorites.edit().putBoolean(row.key, true).apply();
                    renderRows();
                })
                .setNegativeButton(R.string.common_cancel, null).show();
    }

    private void more(View anchor) {
        PopupMenu menu = new PopupMenu(new ContextThemeWrapper(this, R.style.ChatDirectoryMenu), anchor);
        menu.setForceShowIcon(true);
        var tint = getColorStateList(R.color.luma_accent_text);
        menu.getMenu().add(R.string.group_ui_create).setIcon(R.drawable.lucide_users)
                .setIconTintList(tint).setOnMenuItemClickListener(item -> {
            startActivity(new Intent(this, GroupCreateActivity.class));
            return true;
        });
        menu.getMenu().add(R.string.group_requests_title).setIcon(R.drawable.chat_ic_friend_request)
                .setIconTintList(tint).setOnMenuItemClickListener(item -> {
            startActivity(new Intent(this, GroupFriendRequestsActivity.class));
            return true;
        });
        menu.show();
    }

    @Override protected void onResume() {
        super.onResume();
        main.post(this::openNotification);
    }

    @Override protected void onCallAudioChanged(boolean needsMicrophone) {
        if (!needsMicrophone) main.post(this::openNotification);
    }

    private boolean readyForTap() {
        return foreground && !isFinishing() && sessionIdentity() != null
                && getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED);
    }

    private void openNotification() {
        if (checkingTap || !readyForTap()) return;
        PushCoordinator push = PushCoordinator.get(this);
        PushCoordinator.Target target = push.peekTarget(session.source);
        if (target == null) return;
        if (target.friendRequest) {
            if (!calls.isActive() && !rooms.active() && push.takeTarget(session.source) == target) {
                startActivity(new Intent(this, GroupFriendRequestsActivity.class));
            }
            return;
        }
        if (target.conversation == 0) {
            // Never answer from the notification body. Even explicit actions need a fresh snapshot.
            checkingTap = true;
            run(() -> target.room ? session.data.getShared("/call-rooms/" + target.id)
                    : session.data.callDetail(target.id), detail -> {
                checkingTap = false;
                if (!readyForTap()) return;
                if (push.peekTarget(session.source) != target) { openNotification(); return; }
                if (push.takeTarget(session.source) != target) return;
                if (!target.stillRinging(detail)) {
                    if (target.room) push.roomHandled(session.source, target.id);
                    else push.callHandled(session.source, target.id);
                    return;
                }
                if (target.room) rooms.notification(detail, target.action);
                else calls.notification(detail, target.action);
            }, () -> {
                checkingTap = false;
                if (push.peekTarget(session.source) == target) {
                    push.takeTarget(session.source);
                    loadError();
                } else openNotification();
            });
            return;
        }
        if (calls.isActive() || rooms.active()) return;
        // Leave the tap pending across rotation until both REST checks have completed.
        checkingTap = true;
        run(() -> {
            JSONObject message = session.data.getMessage(target.id);
            if (ChatData.id(message, "messageId") != target.id
                    || ChatData.id(message, "conversationId") != target.conversation) {
                throw new JSONException("Mismatched notification message");
            }
            JSONObject info = session.data.getConversation(target.conversation);
            boolean group = info != null && "GROUP".equals(info.optString("type"));
            new ChatHistoryPage.Detail(info, target.conversation, session.user, group);
            return group ? ConversationRow.Type.GROUP : ConversationRow.Type.DIRECT;
        }, type -> finishNotification(target, type), () -> finishNotification(target, null));
    }

    private void finishNotification(PushCoordinator.Target target, ConversationRow.Type type) {
        checkingTap = false;
        if (!readyForTap() || calls.isActive() || rooms.active()) return;
        PushCoordinator push = PushCoordinator.get(this);
        // An old request cannot open a stale room or steal the next tap.
        if (push.peekTarget(session.source) != target) {
            openNotification();
            return;
        }
        if (push.takeTarget(session.source) != target) return;
        if (type == null) loadError();
        else openConversation(target.conversation, target.id, type);
    }

    @Override
    protected void showInitialScreen(Bundle state) {
        showDirectory(R.layout.chat_activity_list, R.string.chat_title, R.plurals.chat_count,
                ChatDirectoryQuery.Source.CONVERSATIONS);
        favorites = getSharedPreferences("favorites." + accountId(), MODE_PRIVATE);
        showFriends(List.of());
        selectFilter(state == null ? R.id.filterAll : state.getInt("directory.filter", R.id.filterAll));
        LinearLayout filters = findViewById(R.id.chatFilters);
        for (int i = 0; i < filters.getChildCount(); i++) {
            filters.getChildAt(i).setOnClickListener(v -> {
                selectFilter(v.getId());
                renderRows();
            });
        }
        findViewById(R.id.socialBell).setOnClickListener(v -> startActivity(
                new Intent(this, GroupFriendRequestsActivity.class).putExtra(GroupFriendRequestsActivity.ACTIVITY, true)));
        findViewById(R.id.chatMore).setOnClickListener(this::more);
        ImageView search = findViewById(R.id.actionButton);
        search.setVisibility(View.VISIBLE);
        search.setContentDescription(getString(R.string.chat_search));
        search.setImageResource(R.drawable.lucide_search);
        search.setOnClickListener(view -> startActivity(new Intent(this, ChatSearchActivity.class)));
    }
}
