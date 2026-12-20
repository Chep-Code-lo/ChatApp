package com.example.chatapp.chat;

import android.view.View;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.ListView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleEventObserver;
import androidx.lifecycle.ViewModelProvider;
import com.example.chatapp.R;
import com.example.chatapp.chat.ChatForwardModel.Phase;
import java.util.List;

/** DIRECT and GROUP both forward a confirmed message by ID. Media never gets re-uploaded. */
final class ChatForward {
    private final ChatActivity host;
    private final Runnable refresh;
    private final ChatForwardModel model;
    private final Runnable retryReady = this::render;
    private AlertDialog dialog;
    private List<ConversationRow> rows = List.of();

    ChatForward(ChatActivity host, Runnable refresh) {
        this.host = host;
        this.refresh = refresh;
        model = new ViewModelProvider(host).get(ChatForwardModel.class);
        model.bind(host.sessionIdentity());
        model.phase.observe(host, ignored -> render());
        host.getLifecycle().addObserver((LifecycleEventObserver) (owner, event) -> {
            if (event == Lifecycle.Event.ON_RESUME) render();
        });
    }

    void show(long messageId) {
        if (active()) model.start(host.session, messageId);
    }

    void shareContact(long user, String name) {
        if (active()) model.startContact(host.session, user, name);
    }

    private boolean active() {
        return host.foreground && host.sessionIdentity() != null && !host.isFinishing() && !host.isDestroyed()
                && host.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED);
    }

    private void open() {
        AlertDialog.Builder builder = model.contact()
                ? new com.google.android.material.dialog.MaterialAlertDialogBuilder(host)
                : new AlertDialog.Builder(host);
        dialog = builder
                .setTitle(model.contact() ? R.string.profile_share : R.string.chat_message_forward)
                .setView(R.layout.chat_forward_dialog)
                .setPositiveButton(R.string.chat_message_forward, null)
                .setNegativeButton(android.R.string.cancel, (window, which) -> model.clear())
                .setNeutralButton(R.string.chat_forward_more, null)
                .setOnCancelListener(window -> model.clear())
                .show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(view -> {
            if (active()) model.load(host.session);
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            if (active()) model.send(host.session);
        });
        ListView list = dialog.findViewById(R.id.chatForwardTargets);
        if (model.contact()) list.setChoiceMode(ListView.CHOICE_MODE_SINGLE);
        list.setOnItemClickListener((parent, view, position, id) -> {
            if (!active() || !model.choosing()) return;
            long conversation = rows.get(position).id;
            if (!model.toggle(conversation)) {
                list.setItemChecked(position, model.checked(conversation));
                Toast.makeText(host, R.string.chat_forward_max, Toast.LENGTH_SHORT).show();
            }
            render();
        });
    }

    private void render() {
        if (!active()) return;
        Phase phase = model.phase.getValue();
        if (phase == Phase.IDLE) {
            close();
            return;
        }
        if (phase == Phase.SENT) {
            int notice = model.contact() ? R.string.profile_shared : R.string.chat_forward_sent;
            model.clear();
            Toast.makeText(host, notice, Toast.LENGTH_SHORT).show();
            refresh.run();
            return;
        }
        if (dialog == null) open();
        ListView list = dialog.findViewById(R.id.chatForwardTargets);
        List<ConversationRow> page = model.rows();
        if (!rows.equals(page)) {
            int first = list.getFirstVisiblePosition();
            rows = page;
            String[] labels = new String[rows.size()];
            for (int i = 0; i < rows.size(); i++) {
                ConversationRow row = rows.get(i);
                labels[i] = host.getString(row.type == ConversationRow.Type.GROUP
                        ? R.string.chat_forward_group : R.string.chat_forward_direct, row.title);
            }
            list.setAdapter(new ArrayAdapter<>(host, model.contact()
                    ? android.R.layout.simple_list_item_single_choice : android.R.layout.simple_list_item_multiple_choice, labels));
            for (int i = 0; i < rows.size(); i++) {
                if (model.checked(rows.get(i).id)) list.setItemChecked(i, true);
            }
            list.setSelection(first);
        }
        list.setEnabled(model.choosing());
        dialog.setCancelable(phase != Phase.SENDING);
        Button cancel = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        cancel.setEnabled(phase != Phase.SENDING);
        cancel.setText(phase == Phase.REJECTED ? R.string.chat_close : android.R.string.cancel);
        Button more = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        more.setText(phase == Phase.LOAD_ERROR ? R.string.chat_retry : R.string.chat_forward_more);
        more.setVisibility(phase == Phase.LOAD_ERROR || (phase == Phase.CHOOSING && model.hasMore())
                ? View.VISIBLE : View.GONE);
        Button send = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        send.setText(phase == Phase.RETRY ? R.string.chat_retry
                : model.contact() ? R.string.group_ui_share_invite : R.string.chat_message_forward);
        send.setVisibility(phase == Phase.REJECTED ? View.GONE : View.VISIBLE);
        long wait = model.waitMillis();
        send.setEnabled(wait == 0 && model.count() > 0 && (model.choosing() || phase == Phase.RETRY));
        host.main.removeCallbacks(retryReady);
        if (wait > 0) host.main.postDelayed(retryReady, wait);
        TextView status = dialog.findViewById(R.id.chatForwardStatus);
        if (phase == Phase.REJECTED || phase == Phase.RETRY) status.setText(model.error);
        else if (phase == Phase.SENDING) status.setText(R.string.chat_message_sending);
        else if (phase == Phase.LOADING) status.setText(R.string.chat_loading);
        else if (phase == Phase.LOAD_ERROR) status.setText(R.string.chat_load_failed);
        else if (rows.isEmpty()) status.setText(R.string.chat_empty_title);
        else if (model.contact()) status.setText(R.string.profile_choose);
        else status.setText(host.getString(R.string.chat_forward_count, model.count()));
    }

    void close() {
        host.main.removeCallbacks(retryReady);
        if (dialog != null) dialog.dismiss();
        dialog = null;
        rows = List.of();
    }
}
