package com.example.chatapp.chat;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.view.View;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.core.view.OneShotPreDrawListener;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONObject;

public class ChatConversationActivity extends ChatActivity {
    private final ChatHistoryState history = new ChatHistoryState();
    private long conversation;
    private final Runnable reconcileMessages = this::refresh;
    private boolean fetching, refreshPending, olderPending;
    private RecyclerView list;
    private EditText composer;
    private ReplySelection selection;
    private MessageAdapter messageAdapter;
    private ChatVoiceComposer voice;
    private boolean group, loaded, searchPaused, groupClosed;
    private int memberCount;
    private long highlighted;
    private final Runnable clearHighlight = () -> {
        highlighted = 0;
        messageAdapter.highlight(0);
    };
    private final ActivityResultLauncher<Intent> search = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() != RESULT_OK || sessionIdentity() == null) return;
                long id = ChatSearchActivity.selectedMessage(result.getData(), conversation);
                if (id > 0) seekMessage(id, false);
            });

    // Keep the quote with the activity across rotation, without persisting a copy of private text.
    public static final class ReplySelection extends ViewModel {
        private Object owner;
        private long conversation;
        private ChatReply target;
    }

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

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null && !isFinishing()) history.seek(state.getLong(MESSAGE_ID, 0));
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle state) {
        state.putLong(MESSAGE_ID, history.target() != 0 ? history.target() : highlighted);
        super.onSaveInstanceState(state);
    }

    @Override boolean usesChatEvents() { return true; }

    @Override protected boolean usesDirectEvents() { return !group; }

    protected final void showConversation(long id, long anchor, boolean group) {
        this.group = group;
        generation++;
        fetching = false;
        conversation = id;
        history.seek(anchor);
        voice = new ChatVoiceComposer(this, path());
        setContentView(group ? R.layout.group_activity_conversation : R.layout.chat_activity_conversation);
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
        ImageView searchButton = findViewById(group ? R.id.actionButton : R.id.chatSearchMessagesButton);
        searchButton.setVisibility(View.VISIBLE);
        searchButton.setImageResource(R.drawable.lucide_search);
        searchButton.setContentDescription(getString(R.string.chat_search_messages));
        searchButton.setOnClickListener(view -> {
            if (foreground && sessionIdentity() != null) {
                search.launch(ChatSearchActivity.messages(this, conversation, group));
            }
        });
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
        messageAdapter = new MessageAdapter(session.user,
                (message, file) -> voice.play(message, file, group), this::failedAction,
                this::beginReply, this::openOriginal);
        list.setAdapter(messageAdapter);
        composer = findViewById(group ? R.id.groupMessageInput : R.id.chatMessageInput);
        selection = new ViewModelProvider(this).get(ReplySelection.class);
        if (selection.owner != session.identity || selection.conversation != id) {
            selection.owner = session.identity;
            selection.conversation = id;
            selection.target = null;
        }
        findViewById(R.id.chatReplyCancel).setOnClickListener(view -> setReply(null));
        View replyTarget = findViewById(R.id.chatReplyTarget);
        replyTarget.setOnClickListener(view -> {
            if (selection.target != null) openOriginal(selection.target.messageId);
        });
        ViewCompat.replaceAccessibilityAction(replyTarget, AccessibilityActionCompat.ACTION_CLICK,
                getString(R.string.chat_reply_original), (view, args) -> view.performClick());
        setReply(selection.target);
        findViewById(group ? R.id.groupSendButton : R.id.chatSendButton).setOnClickListener(view -> send());
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(RecyclerView view, int dx, int dy) {
                if (dy < 0 && history.target() == 0 && !view.canScrollVertically(-1) && history.before() != null) {
                    loadMessages(true);
                }
                markVisible();
            }
        });
        if (!group) findViewById(R.id.chatSendButton).setEnabled(false);
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (foreground && loaded) showDrafts();
        // REST must also work while the shared socket is offline or still upgrading.
        if (foreground && !fetching && !searchPaused) loadMessages(false);
    }

    private <T> void runConversation(Work<T> operation, Consumer<T> completed, Runnable error) {
        long owner = generation;
        runWhile(() -> owner == generation, operation, completed, failure -> {
            if (failure instanceof ChatData.ApiError) {
                ChatData.ApiError response = (ChatData.ApiError) failure;
                if (response.status == 403 || response.status == 404) {
                    unavailable();
                    return;
                }
            }
            error.run();
        });
    }

    private void unavailable() {
        generation++;
        list.setVisibility(View.INVISIBLE);
        findViewById(group ? R.id.groupSendButton : R.id.chatSendButton).setEnabled(false);
        voice.stop();
        Toast.makeText(this, group ? R.string.group_ui_unavailable : R.string.chat_load_failed,
                Toast.LENGTH_SHORT).show();
        finish();
    }

    private ChatHistoryPage.Detail getDetail() throws Exception {
        return new ChatHistoryPage.Detail(session.data.getConversation(conversation),
                conversation, accountId(), group);
    }

    private void openOriginal(long id) {
        if (!foreground || !loaded || sessionIdentity() == null || id <= 0 || history.target() != 0) return;
        int position = messageAdapter.positionOf(id);
        if (position != RecyclerView.NO_POSITION) {
            list.stopScroll();
            highlightMessage(id, position);
            return;
        }
        // Only traverse this conversation's history. Never construct a cursor from a message ID.
        seekMessage(id, true);
    }

    private void seekMessage(long id, boolean fromQuote) {
        list.stopScroll();
        history.seek(id);
        searchPaused = false;
        olderPending = false;
        boolean older = fromQuote && history.seekBefore();
        if (older && history.before() == null && !fetching) {
            missingMessage();
            return;
        }
        showHistoryStatus(R.string.chat_loading, false);
        // Search results need a fresh membership check and forward sync on return.
        if (foreground && !fetching) loadMessages(older);
    }

    private void missingMessage() {
        history.seek(0);
        Toast.makeText(this, R.string.chat_search_message_missing, Toast.LENGTH_SHORT).show();
    }

    private void highlightMessage(long id, int position) {
        main.removeCallbacks(clearHighlight);
        highlighted = id;
        messageAdapter.highlight(id);
        ((LinearLayoutManager) list.getLayoutManager())
                .scrollToPositionWithOffset(position, list.getHeight() / 4);
        main.postDelayed(clearHighlight, 2500);
    }

    private void loadMessages(boolean older) {
        if (fetching) {
            olderPending |= older;
            refreshPending |= !older;
            return;
        }
        String before = older ? history.before() : null;
        if (older && before == null) return;
        String after = older ? null : history.after();
        boolean initial = !loaded;
        fetching = true;
        if ((!group && initial) || history.target() != 0) {
            showHistoryStatus(R.string.chat_loading, false);
        }
        runConversation(() -> {
            ChatHistoryPage.Detail detail = older ? null : getDetail();
            JSONObject page = session.data.getMessages(conversation, before, after);
            return new ChatHistoryPage(detail, conversation, page, after != null);
        }, page -> {
            fetching = false;
            if (page.detail != null) applyConversation(page.detail);
            boolean follow = !older && highlighted == 0 && (initial || !list.canScrollVertically(1));
            for (JSONObject message : page.messages) {
                ChatTextReceipt.accept(session.outbox, message, conversation, accountId());
            }
            showDrafts();
            // Commit cursors only after the validated page is in the adapter.
            messageAdapter.merge(this, page.messages, history.peerRead());
            boolean more = history.applyPage(older, page.newest, page.next, page.sync);
            loaded = true;
            long target = history.target();
            if (target != 0) {
                int position = messageAdapter.positionOf(target);
                switch (history.locate(position != RecyclerView.NO_POSITION, messageAdapter.messageIdAt(0))) {
                    case MORE:
                        if (foreground) loadMessages(history.seekBefore());
                        return;
                    case PAUSE:
                        searchPaused = true;
                        showHistoryStatus(R.string.chat_load_more, true);
                        return;
                    case MISSING:
                        missingMessage();
                        break;
                    case FOUND:
                        highlightMessage(target, position);
                        break;
                }
            } else if (follow && messageAdapter.getItemCount() > 0 && (initial || !page.messages.isEmpty())) {
                list.scrollToPosition(messageAdapter.getItemCount() - 1);
            }
            list.setVisibility(View.VISIBLE);
            if (group) {
                showGroupStatus();
            } else {
                findViewById(R.id.chatSendButton).setEnabled(true);
                showHistoryStatus(R.string.chat_empty_conversation, false);
            }
            OneShotPreDrawListener.add(list, this::markVisible);
            boolean atTop = olderPending && history.before() != null && !list.canScrollVertically(-1);
            olderPending = false;
            if (!foreground) return;
            if (atTop) {
                refreshPending |= more;
                loadMessages(true);
            } else if (more || refreshPending) {
                refreshPending = false;
                loadMessages(false);
            }
        }, () -> {
            fetching = false;
            boolean missedSync = refreshPending && foreground && history.target() == 0;
            refreshPending = false;
            olderPending = false;
            if (missedSync) {
                loadMessages(false);
                return;
            }
            if (history.target() != 0) {
                searchPaused = true;
                showHistoryStatus(R.string.chat_load_failed, true);
            } else if (group && !older && !loaded) {
                ((TextView) findViewById(R.id.toolbarTitle)).setText(null);
                ((TextView) findViewById(R.id.groupConversationStatus)).setText(R.string.group_ui_load_messages_failed);
                findViewById(R.id.groupSendButton).setEnabled(false);
                list.setVisibility(View.INVISIBLE);
            } else if (!group && initial) {
                showHistoryStatus(R.string.chat_load_failed, true);
            } else if (group && !older) {
                ((TextView) findViewById(R.id.groupConversationStatus)).setText(R.string.group_ui_load_messages_failed);
            } else if (older) {
                loadError();
            }
        });
    }

    private void showHistoryStatus(int label, boolean retry) {
        TextView status = findViewById(group ? R.id.groupConversationStatus : R.id.chatMessagesEmpty);
        boolean seeking = history.target() != 0;
        if (seeking) {
            list.setVisibility(View.INVISIBLE);
            findViewById(group ? R.id.groupSendButton : R.id.chatSendButton).setEnabled(false);
        }
        status.setText(label);
        status.setVisibility(seeking || messageAdapter.getItemCount() == 0 ? View.VISIBLE : View.GONE);
        status.setOnClickListener(retry ? view -> {
            searchPaused = false;
            loadMessages(loaded && history.seekBefore());
        } : null);
    }

    private void applyConversation(ChatHistoryPage.Detail detail) {
        ((TextView) findViewById(R.id.toolbarTitle)).setText(detail.name);
        history.confirmRead(detail.myRead);
        history.setPeer(detail.peerId, detail.peerRead);
        memberCount = detail.memberCount;
    }

    private void showGroupStatus() {
        TextView status = findViewById(R.id.groupConversationStatus);
        status.setText(groupClosed ? getString(R.string.group_members_closed)
                : getString(R.string.group_ui_members_count, memberCount));
        status.setOnClickListener(view -> refresh());
        findViewById(R.id.groupSendButton).setEnabled(!groupClosed);
    }

    private void renderSent(JSONObject saved) {
        messageAdapter.merge(this, List.of(saved), history.peerRead());
        if (!group && history.target() == 0) findViewById(R.id.chatMessagesEmpty).setVisibility(View.GONE);
        list.scrollToPosition(messageAdapter.getItemCount() - 1);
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
        runConversation(() -> {
            try {
                session.data.markRead(conversation, latest);
                return true;
            } catch (ChatData.ApiError failure) {
                if (failure.status != 404) throw failure;
                // A missing message can also cause /read to return 404. Check membership separately.
                return getDetail().myRead >= latest;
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
        int first = layout.findFirstVisibleItemPosition();
        for (int i = layout.findLastVisibleItemPosition(); first >= 0 && i >= first; i--) {
            long id = messageAdapter.messageIdAt(i);
            if (id > 0) return id;
        }
        return 0;
    }

    private void showDrafts() {
        List<ChatOutbox.Draft> drafts = session.outbox.snapshot(conversation);
        messageAdapter.showDrafts(drafts);
        if (group && drafts.stream().anyMatch(d -> d.failure == ChatOutbox.Failure.GROUP_CLOSED)) {
            groupClosed = true;
            findViewById(R.id.groupSendButton).setEnabled(false);
            ((TextView) findViewById(R.id.groupConversationStatus)).setText(R.string.group_members_closed);
        }
    }

    private boolean canSendText() {
        return foreground && sessionIdentity() != null && loaded && history.target() == 0 && !groupClosed;
    }

    private void beginReply(ChatReply reply) {
        if (!canSendText() || messageAdapter.positionOf(reply.messageId) == RecyclerView.NO_POSITION) return;
        setReply(reply);
        composer.requestFocus();
        if (composer.getShowSoftInputOnFocus()) {
            WindowCompat.getInsetsController(getWindow(), composer).show(WindowInsetsCompat.Type.ime());
        }
    }

    private void setReply(ChatReply reply) {
        selection.target = reply;
        findViewById(R.id.chatReplyPanel).setVisibility(reply == null ? View.GONE : View.VISIBLE);
        // The current voice uploader cannot attach a reply target.
        if (!group) findViewById(R.id.chatRecordButton).setEnabled(reply == null);
        TextView sender = findViewById(R.id.chatReplySender);
        TextView preview = findViewById(R.id.chatReplyPreview);
        if (reply == null) {
            sender.setText(null);
            preview.setText(null);
            return;
        }
        String name = reply.senderName.isBlank() ? getString(R.string.chat_reply_unknown) : reply.senderName;
        sender.setText(getString(R.string.chat_reply_sender, name));
        preview.setText(reply.preview.isBlank() ? getString(R.string.chat_file) : reply.preview);
    }

    private void send() {
        if (!canSendText()) return;
        String text = composer.getText().toString();
        if (!ChatOutbox.validText(text)) {
            composer.setError(getString(text.isBlank() ? R.string.chat_message_empty : R.string.chat_message_too_long));
            return;
        }
        ChatReply reply = selection.target;
        ChatOutbox.Draft existing = session.outbox.matching(conversation, text, reply);
        if (existing != null && existing.failure != ChatOutbox.Failure.RETRYABLE) {
            if (existing.failure != null) failedAction(existing);
            else composer.setError(getString(R.string.chat_message_sending));
            return;
        }
        ChatOutbox.Draft draft = existing == null
                ? session.outbox.queue(conversation, text, reply) : session.outbox.retry(existing);
        if (draft == null) return;
        composer.setError(null);
        composer.setText("");
        setReply(null);
        submitText(draft);
    }

    private void submitText(ChatOutbox.Draft draft) {
        showDrafts();
        if (!group) findViewById(R.id.chatMessagesEmpty).setVisibility(View.GONE);
        list.scrollToPosition(messageAdapter.getItemCount() - 1);
        session.sendText(draft);
    }

    private void failedAction(ChatOutbox.Draft draft) {
        if (!foreground || sessionIdentity() == null || session.outbox.find(draft.id) != draft) return;
        if (draft.failure == ChatOutbox.Failure.RETRYABLE && canSendText()) {
            ChatOutbox.Draft attempt = session.outbox.retry(draft);
            if (attempt != null) submitText(attempt);
            return;
        }
        int reason = groupClosed ? R.string.group_members_closed
                : draft.failure == ChatOutbox.Failure.CONFLICT ? R.string.chat_text_conflict
                : draft.failure == ChatOutbox.Failure.REPLY_MISSING ? R.string.chat_reply_missing
                : R.string.chat_text_rejected;
        new AlertDialog.Builder(this)
                .setTitle(R.string.chat_message_failed)
                .setMessage(reason)
                .setNegativeButton(R.string.chat_close, null)
                .setPositiveButton(R.string.chat_discard_failed, (dialog, which) -> {
                    if (sessionIdentity() != null && session.outbox.discard(draft)) {
                        showDrafts();
                        if (!group) showHistoryStatus(R.string.chat_empty_conversation, false);
                    }
                }).show();
    }

    @Override
    void onTextResult(long id, JSONObject saved, ChatOutbox.Failure failure) {
        if (conversation != id) return;
        if (failure == ChatOutbox.Failure.UNAVAILABLE) {
            unavailable();
            return;
        }
        if (failure == ChatOutbox.Failure.REPLY_MISSING) {
            Toast.makeText(this, R.string.chat_reply_missing, Toast.LENGTH_SHORT).show();
        }
        if (loaded) {
            boolean follow = history.target() == 0 && highlighted == 0 && !list.canScrollVertically(1);
            showDrafts();
            if (saved != null) {
                messageAdapter.merge(this, List.of(saved), history.peerRead());
                if (follow) list.scrollToPosition(messageAdapter.getItemCount() - 1);
            }
        }
        if (saved != null || failure == ChatOutbox.Failure.CONFLICT) scheduleSync();
    }

    @Override
    void onChatEvent(String type, JSONObject data) {
        if (!foreground || ChatData.id(data, "conversationId") != conversation) return;
        switch (type) {
            case "conversation.read":
                long reader = ChatData.id(data, "userId");
                long marker = ChatData.id(data, "lastReadMessageId");
                if (reader == 0 || marker == 0) return;
                if (history.readReceipt(accountId(), reader, marker)) {
                    messageAdapter.merge(this, List.of(), history.peerRead());
                } else if (!loaded && !group && reader != accountId()) {
                    scheduleSync();
                }
                return;
            case "message.created":
                if (loaded && history.target() == 0 && ChatData.id(data, "messageId") > 0
                        && ChatData.id(data.optJSONObject("sender"), "userId") > 0
                        && !data.isNull("type") && data.optJSONArray("attachments") != null) {
                    boolean follow = highlighted == 0 && !list.canScrollVertically(1);
                    messageAdapter.merge(this, List.of(data), history.peerRead());
                    if (!group) findViewById(R.id.chatMessagesEmpty).setVisibility(View.GONE);
                    if (follow) list.scrollToPosition(messageAdapter.getItemCount() - 1);
                }
                // A gap can precede an event. Only REST advances syncCursor and the readable range.
                scheduleSync();
                return;
            case "conversation.updated":
            case "message.reaction.updated":
                scheduleSync();
                break;
            default:
                break;
        }
    }

    private void scheduleSync() {
        if (!main.hasCallbacks(reconcileMessages)) main.postDelayed(reconcileMessages, 150);
    }

    @Override
    protected void refresh() {
        main.removeCallbacks(reconcileMessages);
        if (fetching || history.target() != 0) {
            refreshPending = true;
        } else if (conversation != 0 && foreground) {
            loadMessages(false);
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
        main.removeCallbacks(reconcileMessages);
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
        if (saved == null || ChatData.id(saved, "conversationId") != conversation || ChatData.id(saved, "messageId") <= 0) {
            loadError();
            refresh();
            return;
        }
        renderSent(saved);
        refresh();
    }

    private String path() {
        return "/conversations/" + conversation;
    }
}
