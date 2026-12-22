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
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.ViewModel;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.example.chatapp.core.utils.QuantityText;
import com.example.chatapp.core.push.PushCoordinator;
import com.example.chatapp.media.MediaGalleryDialog;
import com.example.chatapp.media.MediaPickerDialog;
import com.example.chatapp.media.MediaPreviewDialog;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

public class ChatConversationActivity extends ChatActivity {
    private ChatHistoryState history = new ChatHistoryState();
    private long conversation;
    private long directPeer;
    private ConversationExtras extras;
    private final Runnable reconcileMessages = this::refresh;
    private boolean fetching, refreshPending, olderPending;
    private RecyclerView list;
    private EditText composer;
    private View attachButton, photoButton, recordButton, sendButton;
    private boolean checkingGroup;
    private ReplySelection selection;
    private MessageAdapter messageAdapter;
    private ChatReactions reactions;
    private ChatForward forward;
    private ChatTranslation translation;
    private ChatAi ai;
    private MediaPreviewDialog preview;
    private ChatVoiceComposer voice;
    private MediaPickerDialog.ChatPicker attachmentPicker;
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
    protected static final String MESSAGE_ID = "messageId";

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
        if (isFinishing()) return;
        if (state != null && !isFinishing()) history.seek(state.getLong(MESSAGE_ID, 0));
    }

    @Override
    protected void onSaveInstanceState(@NonNull Bundle state) {
        state.putLong(MESSAGE_ID, history.target() != 0 ? history.target() : highlighted);
        super.onSaveInstanceState(state);
    }

    @Override protected boolean usesChatEvents() { return true; }

    @Override boolean showsConversation(long id) {
        return id == conversation && loaded && history.target() == 0 && list.isShown()
                && getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED);
    }

    @Override protected boolean usesDirectEvents() { return !group; }

    protected final void showConversation(long id, long anchor, boolean group) {
        this.group = group;
        main.removeCallbacks(reconcileMessages);
        if (conversation != 0) history = new ChatHistoryState();
        loaded = searchPaused = refreshPending = olderPending = groupClosed = false;
        generation++;
        fetching = false;
        conversation = id;
        history.seek(anchor);
        voice = new ChatVoiceComposer(this, path(), group);
        setContentView(R.layout.chat_activity_conversation);
        ChatInsets.bind(findViewById(R.id.screenRoot));
        extras = new ConversationExtras(this, id);
        findViewById(R.id.chatCallButton).setOnClickListener(v -> dial(false));
        findViewById(R.id.chatVideoButton).setOnClickListener(v -> dial(true));
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
        ImageView searchButton = findViewById(R.id.chatSearchMessagesButton);
        searchButton.setVisibility(View.VISIBLE);
        searchButton.setImageResource(R.drawable.lucide_search);
        searchButton.setContentDescription(getString(R.string.chat_search_messages));
        searchButton.setOnClickListener(view -> {
            if (foreground && sessionIdentity() != null) {
                search.launch(ChatSearchActivity.messages(this, conversation, group));
            }
        });
        findViewById(R.id.chatCallButton).setEnabled(false);
        findViewById(R.id.chatVideoButton).setEnabled(false);
        MediaGalleryDialog.bind(this, findViewById(R.id.chatMenuButton), session.user, id,
                (path, success, failure) -> runWithError(() -> get(path), success, e -> failure.accept(httpStatus(e))), session.files, this::showSharedLinks);
        list = findViewById(R.id.chatMessagesList);
        list.setLayoutManager(new LinearLayoutManager(this));
        messageAdapter = new MessageAdapter(session.user,
                voice, this::failedAction,
                this::showActions, this::openOriginal);
        messageAdapter.showSenders(group);
        reactions = new ChatReactions(this, id, messageAdapter, this::canSend);
        forward = new ChatForward(this, this::refresh);
        translation = new ChatTranslation(this, messageAdapter::refreshRow);
        messageAdapter.bindInteractions(reactions::inspect, translation);
        messageAdapter.bindThumbnails(session.data, session::isActive);
        messageAdapter.onPreview(this::previewAttachment);
        list.setAdapter(messageAdapter);
        composer = findViewById(R.id.chatMessageInput);
        ai = new ChatAi(this, id, composer, messageAdapter, this::openOriginal);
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
        attachButton = findViewById(R.id.chatAttachButton);
        photoButton = findViewById(R.id.chatPhotoButton);
        recordButton = findViewById(R.id.chatRecordButton);
        sendButton = findViewById(R.id.chatSendButton);
        attachmentPicker = MediaPickerDialog.bindChat(this, session.identity, session.user, id,
                session.files, this::onUploaded);
        attachButton.setOnClickListener(v -> openPicker(() -> attachmentPicker.open(false)));
        photoButton.setOnClickListener(v -> openPicker(() -> attachmentPicker.open(true)));
        if (getResources().getConfiguration().screenWidthDp < 420) {
            photoButton.setVisibility(View.GONE);
            findViewById(R.id.chatAiWrite).setVisibility(View.GONE);
            attachButton.setContentDescription(getString(R.string.chat_file) + ", " + getString(R.string.chat_image));
            attachButton.setOnClickListener(v -> {
                android.widget.PopupMenu menu = new android.widget.PopupMenu(this, v);
                menu.getMenu().add(R.string.chat_file).setOnMenuItemClickListener(item -> {
                    openPicker(() -> attachmentPicker.open(false));
                    return true;
                });
                menu.getMenu().add(R.string.chat_image).setOnMenuItemClickListener(item -> photoButton.performClick());
                menu.show();
            });
        }
        recordButton.setOnClickListener(v -> {
            if (voiceAvailable()) openPicker(voice::record);
        });
        sendButton.setOnClickListener(v -> send());
        setReply(selection.target);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(RecyclerView view, int dx, int dy) {
                if (dy < 0 && history.target() == 0 && !view.canScrollVertically(-1)) extras.calls(true);
                if (dy < 0 && history.target() == 0 && !view.canScrollVertically(-1) && history.before() != null) {
                    loadMessages(true);
                }
                reactions.visible(view);
                markVisible();
            }
        });
    }

    @Override
    protected void onStart() {
        super.onStart();
        if (foreground) PushCoordinator.get(this).roomOpened(session.source, conversation);
        if (foreground && loaded) {
            showDrafts();
            updateComposer();
        }
        // REST must also work while the shared socket is offline or still upgrading.
        history.invalidateDetail();
        if (foreground && !searchPaused) loadMessages(false);
        if (foreground && loaded) reactions.reconnect(list);
        if (foreground && extras != null) {
            extras.checkRequest();
            extras.calls(false);
        }
    }

    @Override void onChatConnected() {
        history.invalidateDetail();
        super.onChatConnected();
        if (loaded) {
            reactions.reconnect(list);
            extras.checkRequest();
            extras.calls(false);
        }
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

    private ChatSharedLinks sharedLinks;

    private void showSharedLinks() {
        if (!canOpenMedia()) return;
        if (sharedLinks != null) sharedLinks.dismiss();
        sharedLinks = new ChatSharedLinks(this, (before, success, failure) ->
                runConversation(() -> new ChatSharedLinks.Page(new ChatHistoryPage(null, conversation,
                        session.data.getMessages(conversation, before, null), false)), success, failure));
        sharedLinks.show();
    }

    private void unavailable() {
        if (sharedLinks != null) sharedLinks.dismiss();
        main.removeCallbacks(reconcileMessages);
        generation++;
        loaded = false;
        updateComposer();
        list.setVisibility(View.INVISIBLE);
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
        long reactionVersion = messageAdapter.nextReactionVersion();
        boolean initial = !loaded;
        boolean withDetail = history.takeDetail(older);
        if (!older) main.removeCallbacks(reconcileMessages);
        fetching = true;
        if (initial || history.target() != 0) {
            showHistoryStatus(R.string.chat_loading, false);
        }
        runConversation(() -> {
            ChatHistoryPage.Detail detail = withDetail ? getDetail() : null;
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
            reactions.remember(page.messages, before, after, reactionVersion);
            messageAdapter.merge(this, page.messages, history.peerRead());
            if (!older) ai.received(page.messages);
            history.applyPage(older, page.newest, page.next, page.sync);
            boolean more = history.hasContinuation();
            loaded = true;
            long target = history.target();
            if (target != 0) {
                int position = messageAdapter.positionOf(target);
                switch (history.locate(position != RecyclerView.NO_POSITION, messageAdapter.oldestMessageId())) {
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
            if (group && !history.needsRetry()) showGroupStatus();
            else if (!older) findViewById(R.id.toolbarSubtitle).setVisibility(View.GONE);
            showHistoryStatus(R.string.chat_empty_conversation, false);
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
            long delay = older ? 0 : history.syncFailed(withDetail);
            boolean missedSync = older && (refreshPending || history.hasContinuation())
                    && foreground && history.target() == 0;
            refreshPending = false;
            olderPending = false;
            if (missedSync) {
                loadMessages(false);
                return;
            }
            if (history.target() != 0) {
                searchPaused = true;
                showHistoryStatus(R.string.chat_load_failed, true);
            } else if (!older) {
                if (initial) showHistoryStatus(R.string.chat_load_failed, true);
                else {
                    TextView status = findViewById(R.id.toolbarSubtitle);
                    status.setVisibility(View.VISIBLE);
                    status.setText(R.string.chat_load_failed);
                    status.setOnClickListener(v -> refresh());
                }
                if (foreground) main.postDelayed(reconcileMessages, delay);
            } else {
                loadError();
            }
        });
    }

    private void showHistoryStatus(int label, boolean retry) {
        updateComposer();
        TextView status = findViewById(R.id.chatMessagesEmpty);
        boolean seeking = history.target() != 0;
        if (seeking) {
            list.setVisibility(View.INVISIBLE);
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
        ImageView avatar = findViewById(R.id.chatConversationAvatar);
        if (group) bindGroupAvatar(avatar, detail.name, detail.avatarId, conversation);
        else {
            bindAvatar(avatar, detail.name, detail.avatarId);
            bindAvatarLink(avatar, detail.name, R.string.chat_profile, detail.peerId > 0 && detail.peerId != accountId()
                    ? () -> PublicProfileActivity.fromChat(this, detail.peerId) : null);
        }
        ai.snapshot(detail.unreadToken, detail.unreadCount);
        history.confirmRead(detail.myRead);
        acknowledgeRead(detail.myRead);
        history.setPeer(detail.peerId, detail.peerRead);
        if (!group) {
            findViewById(R.id.chatCallButton).setEnabled(detail.peerId > 0);
            findViewById(R.id.chatVideoButton).setEnabled(detail.peerId > 0);
            directPeer = detail.peerId;
            extras.bind(directPeer);
        }
        memberCount = detail.memberCount;
    }

    private void dial(boolean video) {
        if (!canSend() || voice.isUploading() || calls.isActive()) return;
        if (group || video) rooms.start(conversation, video);
        else if (directPeer > 0) calls.start(directPeer);
    }

    void mergeCalls(List<JSONObject> entries) {
        if (entries.isEmpty() || messageAdapter == null) return;
        boolean follow = history.target() == 0 && !list.canScrollVertically(1);
        messageAdapter.mergeCalls(this, entries, this::dial);
        if (follow && messageAdapter.getItemCount() > 0) list.scrollToPosition(messageAdapter.getItemCount()-1);
        if (loaded && history.target() == 0) showHistoryStatus(R.string.chat_empty_conversation, false);
    }

    @Override void refreshCallHistory() {
        if (foreground && extras != null) extras.calls(false);
    }

    private void showGroupStatus() {
        updateComposer();
        TextView status = findViewById(R.id.toolbarSubtitle);
        status.setVisibility(View.VISIBLE);
        status.setText(groupClosed ? getString(R.string.group_members_closed)
                : QuantityText.format(getResources(), R.plurals.group_ui_members_count, memberCount));
        status.setOnClickListener(view -> refresh());
        findViewById(R.id.chatCallButton).setEnabled(!groupClosed);
        findViewById(R.id.chatVideoButton).setEnabled(!groupClosed);
    }

    private void renderSent(JSONObject saved) {
        messageAdapter.merge(this, List.of(saved), history.peerRead());
        if (history.target() == 0) findViewById(R.id.chatMessagesEmpty).setVisibility(View.GONE);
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
            if (confirmed) {
                acknowledgeRead(latest);
                markVisible();
            }
        }, () -> history.finishRead(false));
    }

    private void acknowledgeRead(long messageId) {
        if (messageId > 0) PushCoordinator.get(this).messagesRead(session.source, conversation, messageId);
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
            showGroupStatus();
        }
    }

    private boolean canSend() {
        return foreground && sessionIdentity() != null && loaded && history.target() == 0 && !groupClosed;
    }

    private void updateComposer() {
        // Attachments and voice cannot carry the current text reply target.
        boolean ready = loaded && history.target() == 0 && !groupClosed;
        sendButton.setEnabled(ready);
        findViewById(R.id.chatAiWrite).setEnabled(ready);
        boolean enabled = ready && !checkingGroup && selection.target == null && !calls.isActive();
        attachButton.setEnabled(enabled);
        photoButton.setEnabled(enabled);
        recordButton.setEnabled(enabled && voiceAvailable());
    }

    private boolean voiceAvailable() {
        return !group || getResources().getBoolean(R.bool.chat_shared_voice_enabled);
    }

    private boolean canOpenMedia() {
        return canSend() && !checkingGroup && selection.target == null && !calls.isActive()
                && !voice.isUploading() && getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED)
                && !isFinishing() && !isDestroyed();
    }

    private void openPicker(Runnable picker) {
        if (!canOpenMedia()) return;
        if (!group) {
            picker.run();
            return;
        }
        // Shared conversation detail contains members, but only Group detail exposes CLOSED.
        checkingGroup = true;
        updateComposer();
        runConversation(() -> session.data.getShared("/groups/" + conversation), detail -> {
            checkingGroup = false;
            updateComposer();
            if (!canOpenMedia()) return;
            JSONArray members = detail == null ? null : detail.optJSONArray("members");
            if (members == null || ChatData.id(detail, "conversationId") != conversation) {
                loadError();
                return;
            }
            boolean member = false;
            for (int i = 0; i < members.length(); i++) {
                if (ChatData.id(members.optJSONObject(i), "userId") == session.user) {
                    member = true;
                    break;
                }
            }
            if (!member) {
                unavailable();
            } else if ("CLOSED".equals(detail.optString("status"))) {
                groupClosed = true;
                showGroupStatus();
            } else if ("ACTIVE".equals(detail.optString("status"))) {
                picker.run();
            } else {
                loadError();
            }
        }, () -> {
            checkingGroup = false;
            updateComposer();
            if (foreground) loadError();
        });
    }

    private void previewAttachment(MessageRow row, ChatAttachment file) {
        if (!foreground || sessionIdentity() == null || calls.isActive() || isFinishing()) return;
        closePreview();
        try {
            preview = MediaPreviewDialog.openMessage(this, session.files, row.id, file.fileId, file.type,
                    file.originalName, file.mimeType, file.sizeBytes, file.createdAt);
        } catch (IllegalArgumentException | java.time.DateTimeException invalid) {
            loadError();
        }
    }

    private void closePreview() {
        if (preview != null) {
            preview.close();
            preview = null;
        }
    }

    private void onUploaded(MediaPickerDialog.UploadedAttachment upload) {
        if (sessionIdentity() == null || isFinishing() || isDestroyed()
                || upload.accountId != session.user || upload.conversationId != conversation) return;
        if (!ChatAttachment.valid(upload.fileId, upload.type)) {
            Toast.makeText(this, R.string.chat_upload_missing, Toast.LENGTH_SHORT).show();
            return;
        }
        // On rotation the picker may finish before the replacement screen loads its first page.
        ChatAttachment file = new ChatAttachment(upload.fileId, upload.type, upload.originalName,
                upload.mimeType, upload.sizeBytes, false);
        ChatOutbox.Draft draft = session.outbox.queueAttachment(conversation, file);
        if (draft == null) return;
        if (groupClosed) {
            session.outbox.fail(draft, ChatOutbox.Failure.GROUP_CLOSED);
            showDrafts();
            return;
        }
        submitMessage(draft);
    }

    private void showActions(MessageRow row) {
        if (!canSend() || row.id <= 0 || messageAdapter.positionOf(row.id) < 0) return;
        List<Integer> options = new ArrayList<>();
        options.add(R.string.chat_message_reply);
        options.add(R.string.chat_message_forward);
        if (row.textMessage) {
            options.add(R.string.chat_translate_message);
            options.add(R.string.chat_translation_language);
            options.add(R.string.ai_safety);
            options.add(R.string.ai_ask_message);
        }
        if (messageAdapter.hasReactions(row.id)) {
            options.add(R.string.chat_reactions);
            options.add(R.string.chat_reaction_remove);
        }
        String[] labels = new String[options.size()];
        for (int i = 0; i < labels.length; i++) labels[i] = getString(options.get(i));
        reactions.show(new MaterialAlertDialogBuilder(this)
                .setCustomTitle(reactions.choices(row.id))
                .setItems(labels, (dialog, which) -> {
                    if (!canSend() || messageAdapter.positionOf(row.id) < 0) return;
                    int action = options.get(which);
                    if (action == R.string.chat_message_reply) {
                        beginReply(new ChatReply(row.id, row.sender, row.preview()));
                    } else if (action == R.string.chat_message_forward) {
                        forward.show(row.id);
                    } else if (action == R.string.chat_translate_message) {
                        translation.show(row.id, false);
                    } else if (action == R.string.chat_translation_language) {
                        translation.show(row.id, true);
                    } else if (action == R.string.ai_safety) {
                        ai.safety(row, false);
                    } else if (action == R.string.ai_ask_message) {
                        ai.history.askAbout(row);
                    } else if (action == R.string.chat_reactions) {
                        reactions.inspect(row.id);
                    } else if (action == R.string.chat_reaction_remove) {
                        reactions.change(row.id, null);
                    }
                }).create());
    }

    private void beginReply(ChatReply reply) {
        if (!canSend() || !composer.isShown()
                || messageAdapter.positionOf(reply.messageId) == RecyclerView.NO_POSITION) return;
        setReply(reply);
        ChatMotion.reveal(findViewById(R.id.chatReplyPanel));
        composer.requestFocus();
        if (composer.getShowSoftInputOnFocus()) {
            WindowCompat.getInsetsController(getWindow(), composer).show(WindowInsetsCompat.Type.ime());
        }
    }

    private void setReply(ChatReply reply) {
        selection.target = reply;
        updateComposer();
        findViewById(R.id.chatReplyPanel).setVisibility(reply == null ? View.GONE : View.VISIBLE);
        TextView sender = findViewById(R.id.chatReplySender);
        TextView preview = findViewById(R.id.chatReplyPreview);
        if (reply == null) {
            sender.setText(null);
            preview.setText(null);
            return;
        }
        String name = reply.senderName.isBlank() ? getString(R.string.chat_reply_unknown) : reply.senderName;
        sender.setText(getString(R.string.chat_reply_sender, name));
        preview.setText(reply.preview.isBlank() ? getString(R.string.chat_file)
                : MessageAdapter.contactPreview(this, reply.preview));
    }

    private void send() {
        if (!canSend()) return;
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
        ChatMotion.pop(sendButton);
        composer.setError(null);
        composer.setText("");
        setReply(null);
        submitMessage(draft);
    }

    private void submitMessage(ChatOutbox.Draft draft) {
        if (loaded && history.target() == 0) {
            showDrafts();
            findViewById(R.id.chatMessagesEmpty).setVisibility(View.GONE);
            list.scrollToPosition(messageAdapter.getItemCount() - 1);
            ChatMotion.message(list, draft.localId, true);
        }
        session.sendMessage(draft);
    }

    private void failedAction(ChatOutbox.Draft draft) {
        if (!foreground || sessionIdentity() == null || session.outbox.find(draft.id) != draft) return;
        if (draft.failure == ChatOutbox.Failure.RETRYABLE && canSend()) {
            ChatOutbox.Draft attempt = session.outbox.retry(draft);
            if (attempt != null) submitMessage(attempt);
            return;
        }
        int reason = groupClosed ? R.string.group_members_closed
                : draft.failure == ChatOutbox.Failure.CONFLICT
                    ? (draft.attachment == null ? R.string.chat_text_conflict : R.string.chat_attachment_conflict)
                : draft.failure == ChatOutbox.Failure.REPLY_MISSING ? R.string.chat_reply_missing
                : draft.failure == ChatOutbox.Failure.ATTACHMENT_MISSING ? R.string.chat_upload_missing
                : R.string.chat_text_rejected;
        new AlertDialog.Builder(this)
                .setTitle(R.string.chat_message_failed)
                .setMessage(reason)
                .setNegativeButton(R.string.chat_close, null)
                .setPositiveButton(R.string.chat_discard_failed, (dialog, which) -> {
                    if (sessionIdentity() != null && session.outbox.discard(draft)) {
                        showDrafts();
                        showHistoryStatus(R.string.chat_empty_conversation, false);
                    }
                }).show();
    }

    @Override
    void onMessageResult(long id, JSONObject saved, ChatOutbox.Failure failure) {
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
    protected void onChatEvent(String type, JSONObject data) {
        if (foreground && type != null && type.startsWith("friend.") && extras != null) extras.checkRequest();
        if (!foreground || ChatData.id(data, "conversationId") != conversation) return;
        switch (type) {
            case "group.updated":
            case "group.member.removed":
            case "group.member.added":
            case "group.member.role.updated":
                if (group) {
                    if (("group.member.removed".equals(type) && data.optLong("userId") == accountId())
                            || ("group.updated".equals(type) && "CLOSED".equals(data.optString("status")))) {
                        unavailable();
                    } else {
                        history.invalidateDetail();
                        scheduleSync();
                    }
                }
                return;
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
                if (loaded && history.target() == 0 && ChatData.isTimelineMessage(data)) {
                    boolean follow = highlighted == 0 && !list.canScrollVertically(1);
                    int before = messageAdapter.getItemCount();
                    messageAdapter.merge(this, List.of(data), history.peerRead());
                    ai.received(List.of(data));
                    findViewById(R.id.chatMessagesEmpty).setVisibility(View.GONE);
                    if (follow) {
                        list.scrollToPosition(messageAdapter.getItemCount() - 1);
                        if (messageAdapter.getItemCount() > before) {
                            long id = ChatData.id(data, "messageId");
                            MessageRow row = messageAdapter.message(id);
                            if (row != null && !row.own) ChatMotion.message(list, id, false);
                        }
                    }
                }
                // A gap can precede an event. Only REST advances syncCursor and the readable range.
                scheduleSync();
                return;
            case "conversation.updated":
                scheduleSync();
                break;
            case "message.reaction.updated":
                reactions.event(data);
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
            scheduleSync();
        }
    }

    @Override
    protected void onCallAudioChanged(boolean needsMicrophone) {
        if (attachButton != null) updateComposer();
        if (calls.isActive()) closePreview();
        if (voice != null) {
            voice.onCallAudioChanged(needsMicrophone);
        }
    }

    @Override
    protected void onStop() {
        closePreview();
        if (reactions != null) reactions.close();
        if (forward != null) forward.close();
        if (ai != null) ai.stop();
        if (translation != null) translation.close();
        main.removeCallbacks(reconcileMessages);
        if (voice != null) {
            voice.stop();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        if (sharedLinks != null) sharedLinks.dismiss();
        if (messageAdapter != null) messageAdapter.close();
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
