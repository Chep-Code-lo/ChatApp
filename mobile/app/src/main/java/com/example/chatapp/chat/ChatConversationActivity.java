package com.example.chatapp.chat;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONObject;

public class ChatConversationActivity extends ChatActivity {
    private final ChatHistoryState history = new ChatHistoryState();
    private long conversation, readThrough;
    private boolean fetching, sending, refreshPending, olderPending;
    private RecyclerView list;
    private EditText composer;
    private MessageAdapter messageAdapter;
    private ChatVoiceComposer voice;
    private boolean group;

    private static final String CONVERSATION_ID = "conversationId";
    private static final String MESSAGE_ID = "messageId";

    static Intent intent(Context context, long conversationId, long messageId) {
        return new Intent(context, ChatConversationActivity.class)
                .putExtra(CONVERSATION_ID, conversationId)
                .putExtra(MESSAGE_ID, messageId);
    }

    @Override
    protected void showInitialScreen(Bundle state) {
        long conversationId = getIntent().getLongExtra(CONVERSATION_ID, 0);
        if (conversationId <= 0) {
            finish();
            return;
        }
        showConversation(conversationId, getIntent().getLongExtra(MESSAGE_ID, 0), false);
    }

    @Override protected boolean usesDirectEvents() { return !group; }

    protected final void showConversation(long id, long anchor, boolean group) {
        this.group = group;
        generation++;
        fetching = false;
        sending = false;
        conversation = id;
        readThrough = 0;
        voice = new ChatVoiceComposer(this, path());
        setContentView(group ? R.layout.group_activity_conversation : R.layout.chat_activity_conversation);
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
        if (group) {
            findViewById(R.id.groupAttachmentButton).setEnabled(false);
            findViewById(R.id.groupSendButton).setEnabled(false);
            TextView status = findViewById(R.id.groupConversationStatus);
            status.setText(R.string.group_ui_loading);
            status.setOnClickListener(view -> refresh());
        } else {
            for (int hidden : new int[]{R.id.chatAttachButton, R.id.chatTranslationLanguage, R.id.toolbarSubtitle}) {
                findViewById(hidden).setVisibility(View.GONE);
            }
            findViewById(R.id.chatRecordButton).setOnClickListener(view -> voice.record());
            findViewById(R.id.chatCallButton).setOnClickListener(view -> {
                if (!voice.isUploading()) calls.start(path());
            });
            findViewById(R.id.chatMenuButton).setOnClickListener(view -> calls.history(path(), null));
        }
        list = findViewById(group ? R.id.groupMessagesRecycler : R.id.chatMessagesList);
        list.setLayoutManager(new LinearLayoutManager(this));
        messageAdapter = new MessageAdapter(session.user, (message, file) -> voice.play(message, file, group));
        list.setAdapter(messageAdapter);
        composer = findViewById(group ? R.id.groupMessageInput : R.id.chatMessageInput);
        ChatOutbox.Draft pending = session.outbox.pending(id);
        if (pending != null) {
            composer.setText(pending.text);
        }
        findViewById(group ? R.id.groupSendButton : R.id.chatSendButton).setOnClickListener(view -> send());
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(RecyclerView view, int dx, int dy) {
                if (dy < 0 && !view.canScrollVertically(-1) && history.before() != null) {
                    loadMessages(true, 0, false);
                }
                markVisible();
            }
        });
        if (!group) loadMessages(false, anchor, true);
    }

    private <T> void runConversation(Work<T> operation, Consumer<T> completed, Runnable error) {
        long owner = generation;
        runWhile(() -> owner == generation, operation, completed, failure -> {
            if (group && failure instanceof ChatData.ApiError) {
                ChatData.ApiError response = (ChatData.ApiError) failure;
                if (response.status == 403 || response.status == 404) {
                    // The group may have become inaccessible while loading an older page.
                    generation++;
                    list.setVisibility(View.INVISIBLE);
                    findViewById(R.id.groupSendButton).setEnabled(false);
                    voice.stop();
                    Toast.makeText(this, R.string.group_ui_unavailable, Toast.LENGTH_SHORT).show();
                    finish();
                    return;
                }
            }
            error.run();
        });
    }

    private void loadMessages(boolean older, long anchor, boolean initial) {
        if (fetching) {
            olderPending |= older;
            return;
        }
        fetching = true;
        String path = path();
        String before = older ? history.before() : null;
        String after = older ? null : history.after();
        runConversation(() -> {
            JSONObject info = older ? null : group
                    ? session.data.getConversation(conversation) : session.data.get(path);
            if (group && !older && (!"GROUP".equals(info.getString("type"))
                    || info.getLong("conversationId") != conversation || info.isNull("name")
                    || info.getString("name").isBlank() || !hasCurrentMember(info))) {
                throw new IllegalStateException("Invalid group conversation");
            }
            List<JSONObject> fetched = new ArrayList<>();
            String boundary = before;
            if (anchor > 0) {
                // The legacy DIRECT search endpoint returns a numeric message anchor.
                fetched.add(session.data.get(path + "/messages/" + anchor));
                boundary = Long.toString(anchor);
            }
            JSONObject page = group ? session.data.getMessages(conversation, boundary, after)
                    : session.data.get(path + "/messages" + ChatData.messagePage(boundary, after, 30));
            fetched.addAll(items(page));
            long newest = 0;
            for (JSONObject message : fetched) {
                if (message.optLong("conversationId") != conversation || message.optLong("messageId") <= 0) {
                    throw new IllegalStateException("Invalid conversation history");
                }
                newest = Math.max(newest, message.optLong("messageId"));
            }
            // Only the legacy DIRECT CursorPage uses numeric IDs as after cursors.
            String sync = ChatData.syncCursor(page);
            if (!group && !older && !page.has("syncCursor") && newest > 0) {
                sync = Long.toString(newest);
            }
            return new History(info, fetched, ChatData.cursor(page), sync, newest);
        }, result -> {
            fetching = false;
            if (result.info != null) {
                applyConversation(result.info);
            }
            boolean follow = !older && anchor == 0 && (initial || !list.canScrollVertically(1));
            render(result.messages, follow, anchor);
            boolean more = history.applyPage(older, result.newest, result.cursor, result.sync);
            list.post(this::markVisible);
            boolean atTop = olderPending && history.before() != null && !list.canScrollVertically(-1);
            olderPending = false;
            if (atTop) {
                refreshPending |= more;
                loadMessages(true, 0, false);
            } else if (more || refreshPending) {
                refreshPending = false;
                loadMessages(false, 0, false);
            }
        }, () -> {
            fetching = false;
            refreshPending = false;
            olderPending = false;
            if (group && !older) {
                ((TextView) findViewById(R.id.toolbarTitle)).setText(null);
                ((TextView) findViewById(R.id.groupConversationStatus)).setText(R.string.group_ui_load_messages_failed);
                findViewById(R.id.groupSendButton).setEnabled(false);
                list.setVisibility(View.INVISIBLE);
            } else if (initial || older) {
                loadError();
            }
        });
    }

    private boolean hasCurrentMember(JSONObject info) {
        var members = info.optJSONArray("members");
        if (members == null) return false;
        for (int i = 0; i < members.length(); i++) {
            JSONObject member = members.optJSONObject(i);
            if (member != null && member.optLong("userId") == accountId()) return true;
        }
        return false;
    }

    private static final class History {
        final JSONObject info;
        final List<JSONObject> messages;
        final String cursor, sync;
        final long newest;

        History(JSONObject info, List<JSONObject> messages, String cursor, String sync, long newest) {
            this.info = info;
            this.messages = messages;
            this.cursor = cursor;
            this.sync = sync;
            this.newest = newest;
        }
    }

    private void applyConversation(JSONObject info) {
        if (group) {
            ((TextView) findViewById(R.id.toolbarTitle)).setText(info.optString("name"));
            ((TextView) findViewById(R.id.groupConversationStatus)).setText(
                    getString(R.string.group_ui_members_count, info.optJSONArray("members").length()));
            findViewById(R.id.groupSendButton).setEnabled(true);
            list.setVisibility(View.VISIBLE);
            return;
        }
        JSONObject peer = info.optJSONObject("peer");
        ((TextView) findViewById(R.id.toolbarTitle)).setText(peer == null ? "" : peer.optString("displayName"));
        readThrough = Math.max(readThrough, info.optLong("peerLastReadMessageId"));
    }

    private void render(List<JSONObject> page, boolean scrollEnd, long anchor) {
        messageAdapter.merge(this, page, readThrough);
        int count = messageAdapter.getItemCount();
        if (!group) findViewById(R.id.chatMessagesEmpty).setVisibility(count == 0 ? View.VISIBLE : View.GONE);
        if (anchor > 0) {
            int position = messageAdapter.positionOf(anchor);
            if (position != RecyclerView.NO_POSITION) {
                list.scrollToPosition(position);
            }
        } else if (scrollEnd && !page.isEmpty() && count > 0) {
            list.scrollToPosition(count - 1);
        }
    }

    private void markVisible() {
        if (!foreground || conversation == 0 || !list.isShown()
                || messageAdapter.getItemCount() == 0 || list.hasPendingAdapterUpdates()) {
            return;
        }
        long latest = history.beginRead(lastVisibleMessage());
        if (latest == 0) {
            return;
        }
        String path = path();
        runConversation(() -> {
            if (!group) {
                session.data.post(path + "/read", ChatData.object("messageId", latest));
                return true;
            }
            try {
                session.data.markRead(conversation, latest);
                return true;
            } catch (ChatData.ApiError failure) {
                if (failure.status != 404) throw failure;
                // A missing message can also cause /read to return 404. Check membership separately.
                JSONObject info = session.data.getConversation(conversation);
                if (info == null || info.optLong("conversationId") != conversation
                        || !"GROUP".equals(info.optString("type")) || !hasCurrentMember(info)) throw failure;
                return false;
            }
        }, confirmed -> {
            history.finishRead(confirmed);
            if (confirmed) markVisible();
        }, () -> history.finishRead(false));
    }

    private long lastVisibleMessage() {
        if (!(list.getLayoutManager() instanceof LinearLayoutManager)) {
            return 0;
        }
        LinearLayoutManager layout = (LinearLayoutManager) list.getLayoutManager();
        return messageAdapter.messageIdAt(layout.findLastVisibleItemPosition());
    }

    private void send() {
        String text = composer.getText().toString();
        if (sending || text.isBlank()) {
            return;
        }
        if (text.length() > 4000) {
            loadError();
            return;
        }
        sending = true;
        long id = conversation;
        ChatOutbox.Draft draft = session.outbox.queue(id, text);
        runConversation(() -> {
            JSONObject saved = session.data.sendTextMessage(id, draft.id, draft.text, null);
            if (saved == null || saved.optLong("messageId") <= 0 || saved.optLong("conversationId") != id
                    || !draft.id.equals(saved.optString("clientMessageId"))) {
                throw new IllegalStateException("Mismatched message acknowledgement");
            }
            session.outbox.acknowledge(id, draft);
            return saved;
        }, saved -> {
            sending = false;
            if (composer.getText().toString().equals(draft.text)) {
                composer.setText("");
            }
            render(List.of(saved), true, 0);
            refresh();
        }, () -> {
            sending = false;
            composer.setError(getString(R.string.chat_save_failed));
        });
    }


    @Override
    protected void refresh() {
        if (fetching) {
            refreshPending = true;
        } else if (conversation != 0) {
            loadMessages(false, 0, false);
        }
    }

    @Override
    protected void onConversationChanged(long conversationId) {
        if (conversation == conversationId) {
            refresh();
        }
    }

    @Override
    protected void prepareForCallAudio() {
        if (voice != null) {
            voice.prepareForCall();
        }
    }

    @Override
    protected void onStop() {
        if (voice != null) {
            voice.stop();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (voice != null) {
            voice.close();
        }
        super.onDestroy();
    }

    void onVoiceSent(JSONObject saved) {
        if (saved == null || saved.optLong("conversationId") != conversation || saved.optLong("messageId") <= 0) {
            loadError();
            refresh();
            return;
        }
        render(List.of(saved), true, 0);
        refresh();
    }

    private String path() {
        return "/conversations/" + conversation;
    }
}
