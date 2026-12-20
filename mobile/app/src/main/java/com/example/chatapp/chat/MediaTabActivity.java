package com.example.chatapp.chat;

import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import com.example.chatapp.R;
import com.example.chatapp.group.GroupConversationActivity;
import com.example.chatapp.media.MediaGalleryDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONObject;

/** Conversation selection and shortcuts only. Chat keeps ownership of the message outbox. */
public final class MediaTabActivity extends ChatActivity {
    enum Action { VISUAL, DOCUMENT, VOICE, CALL, FILES }
    private static final String EXTRA = "media.shortcut";

    public static final class Targets extends ViewModel {
        private Object owner;
        private ConversationRow selected;
        private boolean choosing;
        private Action afterChoice;
        private final List<ConversationRow> rows = new ArrayList<>();
        private final Set<Long> ids = new HashSet<>();
        private final Set<String> cursors = new HashSet<>();
        private String next;
        private boolean loaded;

        void resetList() {
            rows.clear();
            ids.clear();
            cursors.clear();
            next = null;
            loaded = false;
        }
    }

    private Targets targets;
    private AlertDialog chooser;
    private ArrayAdapter<String> labels;
    private boolean opening;
    private boolean loading;

    @Override protected void showInitialScreen(Bundle state) {
        setContentView(R.layout.media_activity_picker);
        ChatInsets.bind(findViewById(R.id.screenRoot));
        ((TextView) findViewById(R.id.toolbarTitle)).setText(R.string.media_title);
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
        targets = new ViewModelProvider(this).get(Targets.class);
        if (targets.owner != sessionIdentity()) {
            targets.owner = sessionIdentity();
            targets.selected = null;
            targets.choosing = false;
            targets.afterChoice = null;
            targets.resetList();
        }
        findViewById(R.id.mediaTargetCard).setOnClickListener(view -> choose(null));
        findViewById(R.id.mediaGalleryButton).setOnClickListener(view -> act(Action.VISUAL));
        findViewById(R.id.mediaDocumentButton).setOnClickListener(view -> act(Action.DOCUMENT));
        findViewById(R.id.mediaRecordButton).setOnClickListener(view -> act(Action.VOICE));
        Button call = findViewById(R.id.mediaCallButton);
        call.setText(R.string.media_voice_call);
        call.setOnClickListener(view -> act(Action.CALL));
        displayTarget();
    }

    private String label(ConversationRow row) {
        return row.type == ConversationRow.Type.GROUP
                ? getString(R.string.media_group_target, row.title) : row.title;
    }

    private void displayTarget() {
        ConversationRow row = targets.selected;
        TextView text = findViewById(R.id.mediaTargetText);
        text.setText(row == null ? getString(R.string.media_choose_target)
                : getString(R.string.media_choose_target_hint, label(row)));
        View card = findViewById(R.id.mediaTargetCard);
        card.setContentDescription(text.getText());
        card.setFocusable(true);
        findViewById(R.id.mediaCallButton).setVisibility(row != null && row.type == ConversationRow.Type.DIRECT
                ? View.VISIBLE : View.GONE);
        View files = findViewById(R.id.mediaFilesButton);
        MediaGalleryDialog.bind(this, files, accountId(), row == null ? 0 : row.id,
                (path, success, failure) -> run(() -> get(path), success, failure), mediaFiles());
        if (row == null) {
            files.setEnabled(true);
            files.setOnClickListener(view -> choose(Action.FILES));
        }
    }

    private boolean ready() {
        return foreground && !isFinishing() && !isDestroyed() && sessionIdentity() != null
                && !calls.isActive() && !opening && !getSupportFragmentManager().isStateSaved();
    }

    private void act(Action action) {
        if (!ready()) return;
        ConversationRow row = targets.selected;
        if (row == null) {
            choose(action);
            return;
        }
        if (action == Action.FILES) {
            findViewById(R.id.mediaFilesButton).performClick();
            return;
        }
        boolean group = row.type == ConversationRow.Type.GROUP;
        if (group && action == Action.CALL) return;
        Intent room = group ? new Intent(this, GroupConversationActivity.class)
                .putExtra("chat_id", Long.toString(row.id)) : ChatConversationActivity.intent(this, row.id, 0);
        opening = true;
        startActivity(room.putExtra(EXTRA, action.name()));
    }

    static Action takeAction(Intent intent) {
        String name = intent.getStringExtra(EXTRA);
        intent.removeExtra(EXTRA);
        for (Action action : Action.values()) {
            if (action != Action.FILES && action.name().equals(name)) return action;
        }
        return null;
    }

    private void choose(Action action) {
        if (!ready() || chooser != null) return;
        if (!targets.choosing) {
            targets.resetList();
            targets.afterChoice = action;
            targets.choosing = true;
        }
        labels = new ArrayAdapter<>(this, android.R.layout.simple_list_item_1);
        labels.setNotifyOnChange(false);
        for (ConversationRow row : targets.rows) labels.add(label(row));
        chooser = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.media_choose_target)
                .setAdapter(labels, (dialog, index) -> {
                    if (!ready() || index < 0 || index >= targets.rows.size()) return;
                    targets.selected = targets.rows.get(index);
                    Action next = targets.afterChoice;
                    displayTarget();
                    if (next != null) act(next);
                })
                .setNegativeButton(R.string.common_cancel, null)
                .setNeutralButton(R.string.media_file_load_more, null)
                .create();
        chooser.setOnDismissListener(dialog -> {
            if (dialog != chooser) return;
            chooser = null;
            targets.choosing = false;
            targets.afterChoice = null;
            targets.resetList();
            loading = false;
        });
        chooser.show();
        chooser.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> loadPage());
        if (targets.loaded) showPage(false);
        else loadPage();
    }

    private void loadPage() {
        if (!ready() || chooser == null || loading) return;
        loading = true;
        AlertDialog current = chooser;
        String cursor = targets.next;
        showPage(false);
        runWhile(() -> chooser == current, () -> new ChatDirectoryPage(ChatDirectoryQuery.Source.CONVERSATIONS,
                session.data.getConversations("", cursor), message -> ""), page -> {
            loading = false;
            if (page.next != null && !targets.cursors.add(page.next)) {
                showPage(true);
                return;
            }
            labels.setNotifyOnChange(false);
            for (ConversationRow row : page.rows) {
                if (targets.ids.add(row.id)) {
                    targets.rows.add(row);
                    labels.add(label(row));
                }
            }
            labels.notifyDataSetChanged();
            targets.next = page.next;
            targets.loaded = true;
            showPage(false);
        }, () -> {
            loading = false;
            showPage(true);
        });
    }

    private void showPage(boolean failed) {
        boolean empty = targets.rows.isEmpty();
        chooser.setTitle(failed ? R.string.media_targets_error
                : empty && !loading ? R.string.media_targets_empty : R.string.media_choose_target);
        Button more = chooser.getButton(AlertDialog.BUTTON_NEUTRAL);
        more.setVisibility(loading || failed || targets.next != null ? View.VISIBLE : View.GONE);
        more.setEnabled(!loading);
        more.setText(loading ? R.string.media_file_loading
                : failed ? R.string.media_file_retry : R.string.media_file_load_more);
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        opening = false;
        if (targets != null && targets.choosing && chooser == null) choose(targets.afterChoice);
    }

    @Override protected void onStart() {
        super.onStart();
        // A foreground visit can precede the WS handshake, or the socket may be offline.
        if (foreground && targets.selected != null) refresh();
    }

    @Override protected void onDestroy() {
        if (chooser != null) {
            chooser.setOnDismissListener(null);
            chooser.dismiss();
            chooser = null;
        }
        super.onDestroy();
    }

    @Override protected void onChatEvent(String type, JSONObject data) {
        ConversationRow row = targets.selected;
        if (row == null || ChatData.id(data, "conversationId") != row.id) return;
        if ("group.member.removed".equals(type) && ChatData.id(data, "userId") == accountId()) {
            clearTarget();
        } else if ("group.updated".equals(type) || "conversation.updated".equals(type)) {
            refresh();
        }
    }

    private void clearTarget() {
        targets.selected = null;
        displayTarget();
        android.widget.Toast.makeText(this, R.string.media_gallery_denied, android.widget.Toast.LENGTH_SHORT).show();
    }

    @Override protected void onConversationChanged(long id) {
        if (targets.selected != null && targets.selected.id == id) refresh();
    }

    private boolean checkingTarget;

    @Override protected void refresh() {
        ConversationRow row = targets.selected;
        if (row == null || !foreground || checkingTarget) return;
        checkingTarget = true;
        runWithError(() -> new ChatHistoryPage.Detail(
                session.data.getConversation(row.id), row.id, accountId(), row.type == ConversationRow.Type.GROUP),
                detail -> {
                    checkingTarget = false;
                    if (!foreground || targets.selected != row) return;
                    if (!row.title.equals(detail.name)) {
                        targets.selected = new ConversationRow(row.source, row.type, row.id, 0, detail.name, "", "", 0);
                        displayTarget();
                    }
                }, failure -> {
                    checkingTarget = false;
                    if (!foreground || targets.selected != row) return;
                    if (httpStatus(failure) == 403 || httpStatus(failure) == 404) clearTarget();
                });
    }
}
