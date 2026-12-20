package com.example.chatapp.chat;

import android.content.Context;
import android.graphics.Rect;
import android.text.format.Formatter;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.TouchDelegate;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.SortedList;
import androidx.recyclerview.widget.SortedListAdapterCallback;
import com.example.chatapp.R;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import org.json.JSONObject;

final class MessageAdapter extends RecyclerView.Adapter<MessageAdapter.Holder> {
    private static final Object READ_STATUS = new Object();
    private final long userId;
    interface VoicePlayer {
        void bind(View controls, MessageRow row);
        default void unbind(View controls) {}
    }

    private final VoicePlayer playVoice;
    private final Consumer<ChatOutbox.Draft> failedAction;
    private final Consumer<MessageRow> actions;
    private final LongConsumer openOriginal;
    private final ChatReactionState reactions = new ChatReactionState();
    private LongConsumer inspectReactions;
    private ChatTranslation translation;
    private ChatThumbnails thumbnails;
    private BiConsumer<MessageRow, ChatAttachment> preview;

    void onPreview(BiConsumer<MessageRow, ChatAttachment> action) {
        preview = action;
    }
    // Local rows follow all confirmed messages and never participate in server ID searches.
    private final List<MessageRow> local = new ArrayList<>();
    private boolean showSenders;

    void showSenders(boolean value) {
        showSenders = value;
    }

    private long readThrough;
    private long highlighted;
    private final SortedList<MessageRow> rows = new SortedList<>(MessageRow.class,
            new SortedListAdapterCallback<MessageRow>(this) {
                @Override
                public int compare(MessageRow left, MessageRow right) {
                    int time = Long.compare(left.timestamp, right.timestamp);
                    return time != 0 ? time : Long.compare(left.id, right.id);
                }

                @Override
                public boolean areItemsTheSame(MessageRow left, MessageRow right) {
                    return left.id == right.id;
                }

                @Override
                public boolean areContentsTheSame(MessageRow left, MessageRow right) {
                    return left.sameContent(right);
                }
            });

    MessageAdapter(long userId, VoicePlayer playVoice, Consumer<ChatOutbox.Draft> failedAction) {
        this(userId, playVoice, failedAction, null, null);
    }

    MessageAdapter(long userId, VoicePlayer playVoice, Consumer<ChatOutbox.Draft> failedAction,
                   Consumer<MessageRow> actions, LongConsumer openOriginal) {
        this.userId = userId;
        this.playVoice = playVoice;
        this.failedAction = failedAction;
        this.actions = actions;
        this.openOriginal = openOriginal;
        setHasStableIds(true);
    }

    void bindInteractions(LongConsumer inspectReactions, ChatTranslation translation) {
        this.inspectReactions = inspectReactions;
        this.translation = translation;
    }

    void refreshRow(long id) {
        int position = positionOf(id);
        if (position != RecyclerView.NO_POSITION) notifyItemChanged(position);
    }

    long nextReactionVersion() {
        return reactions.nextVersion();
    }

    void updateReactions(JSONObject data, long version) {
        if (reactions.update(data, version)) refreshRow(ChatData.id(data, "messageId"));
    }

    boolean hasReactions(long id) {
        return !reactions.label(id).isEmpty();
    }

    void bindThumbnails(ChatData data, BooleanSupplier active) {
        close();
        thumbnails = new ChatThumbnails(data, active);
    }

    void close() {
        if (thumbnails != null) thumbnails.close();
        thumbnails = null;
    }

    void showDrafts(List<ChatOutbox.Draft> drafts) {
        if (local.isEmpty() && drafts.isEmpty()) return;
        Set<Long> active = new HashSet<>();
        for (ChatOutbox.Draft draft : drafts) active.add(draft.localId);
        for (int i = local.size() - 1; i >= 0; i--) {
            if (!active.contains(local.get(i).id)) {
                local.remove(i);
                notifyItemRemoved(rows.size() + i);
            }
        }
        // The outbox retains insertion order across retries.
        for (int i = 0; i < drafts.size(); i++) {
            ChatOutbox.Draft draft = drafts.get(i);
            if (i < local.size() && local.get(i).draft == draft) continue;
            MessageRow row = new MessageRow(draft, ChatActivity.time(draft.createdAt));
            if (i == local.size()) {
                local.add(row);
                notifyItemInserted(rows.size() + i);
            } else {
                local.set(i, row);
                notifyItemChanged(rows.size() + i);
            }
        }
    }

    void merge(Context context, List<JSONObject> page, long peerRead) {
        if (!page.isEmpty()) {
            long previousFirst = rows.size() == 0 ? 0 : rows.get(0).id;
            MessageRow[] batch = new MessageRow[page.size()];
            for (int i = 0; i < batch.length; i++) {
                batch[i] = toRow(context, page.get(i));
            }
            if (batch.length == 1) {
                rows.add(batch[0]);
            } else {
                rows.addAll(batch, true);
            }
            // Loading older history can remove a date header on the old first row.
            if (previousFirst > 0 && previousFirst != rows.get(0).id) refreshRow(previousFirst);
            if (!local.isEmpty()) notifyItemChanged(rows.size());
        }
        if (peerRead > readThrough) {
            int start = firstAfter(readThrough);
            int end = firstAfter(peerRead);
            readThrough = peerRead;
            if (end > start) {
                notifyItemRangeChanged(start, end - start, READ_STATUS);
            }
        }
    }

    private MessageRow toRow(Context context, JSONObject message) {
        reactions.seed(message);
        JSONObject forwarded = message.optJSONObject("forwardedFrom");
        String by = forwarded == null ? null : forwarded.optString("senderName", "");
        JSONObject sender = message.optJSONObject("sender");
        boolean own = ChatData.id(sender, "userId") == userId;
        String name = sender == null || sender.isNull("displayName") ? "" : sender.optString("displayName");
        JSONObject voice = voiceOf(message);
        String fileId = voice == null ? null : voice.optString("fileId", null);
        if (!VoiceSendState.validFileId(fileId)) fileId = null;
        boolean playable = voice != null && (fileId != null || voice == message.optJSONObject("voice"));
        List<ChatAttachment> attachments = ChatAttachment.fromMessage(message);
        String body = attachments.isEmpty() ? describe(context, message, false) : textOf(message);
        MessageRow row = new MessageRow(ChatData.id(message, "messageId"), own, name, body,
                ChatActivity.time(message.optString("createdAt")), playable, fileId, ChatReply.fromMessage(message),
                attachments, "TEXT".equals(message.optString("type")) && !body.isBlank(), by,
                message.optString("createdAt"), false, voice == null ? 0 : voice.optLong("durationMs"));
        row.senderId = ChatData.id(sender, "userId");
        return row;
    }

    private static JSONObject voiceOf(JSONObject message) {
        if (!"VOICE".equals(message.optString("type"))) return null;
        var files = message.optJSONArray("attachments");
        if (files == null || files.length() == 0) return message.optJSONObject("voice");
        JSONObject file = files.length() == 1 ? files.optJSONObject(0) : null;
        return file != null && "VOICE".equals(file.optString("kind")) ? file : null;
    }

    private static String textOf(JSONObject message) {
        String field = message.has("text") ? "text" : "originalText";
        return message.isNull(field) ? "" : message.optString(field);
    }

    static String describe(Context context, JSONObject message, boolean preview) {
        String text = textOf(message);
        String type = message.optString("type");
        int label;
        switch (type) {
            case "VOICE":
                JSONObject voice = voiceOf(message);
                return MessageDisplay.voice(context.getString(R.string.chat_voice_message),
                        voice == null ? null : voice.opt("durationMs"));
            case "IMAGE": label = R.string.chat_image; break;
            case "VIDEO": label = R.string.chat_video; break;
            case "FILE": label = R.string.chat_file; break;
            default: return preview ? contactPreview(context, text) : text;
        }
        List<String> names = new ArrayList<>();
        var files = message.optJSONArray("attachments");
        for (int i = 0; files != null && i < files.length(); i++) {
            JSONObject file = files.optJSONObject(i);
            if (file == null || !type.equals(file.optString("kind"))) continue;
            Object name = file.opt("originalName");
            if (name instanceof String && !((String) name).isBlank()) names.add(((String) name).strip());
        }
        return MessageDisplay.media(text, context.getString(label), names, preview);
    }

    static String contactPreview(Context context, String text) {
        ContactCard contact = ContactCard.parse(text);
        return contact == null ? text : context.getString(R.string.profile_card_preview, contact.name);
    }

    private Consumer<Boolean> callback;
    private boolean hasCalls;

    long oldestMessageId() {
        for (int i=0; i<rows.size(); i++) if (rows.get(i).id > 0) return rows.get(i).id;
        return 0;
    }

    void mergeCalls(Context context, List<JSONObject> calls, Consumer<Boolean> redial) {
        callback = redial;
        for (JSONObject call : calls) {
            long id = ChatData.id(call,"callId");
            String stamp = call.optString("createdAt");
            String time = ChatActivity.time(stamp);
            if (id <= 0 || time.isBlank() || call.isNull("endedAt")
                    || MessageDisplay.day(stamp, java.time.ZoneId.systemDefault()).isBlank()) continue;
            boolean own = ChatData.id(call,"callerId") == userId;
            boolean video = "VIDEO".equals(call.optString("media"));
            String duration = MessageDisplay.callDuration(call.opt("durationSeconds"),
                    !call.isNull("connectedAt"), true);
            String status = call.optString("status");
            if (!own && "CANCELLED".equals(status)) status = "MISSED";
            String subtitle = !duration.isEmpty() ? duration : context.getString(ChatCallController.switchCallStatus(status));
            String caller = call.optString("callerName","");
            if (showSenders && !own && !caller.isBlank()) subtitle = caller + " · " + subtitle;
            hasCalls = true;
            int index = rows.add(new MessageRow(Long.MIN_VALUE + id, own, status, subtitle, time, false, null,
                    null, List.of(), false, null, stamp, video));
            if (index + 1 < rows.size()) notifyItemChanged(index + 1);
        }
    }

    @Override public int getItemViewType(int position) {
        return position < rows.size() && rows.get(position).id < 0 ? 1 : 0;
    }

    private void bindCall(Holder holder, MessageRow row, int position) {
        View view = holder.itemView;
        Context context = view.getContext();
        View card = view.findViewById(R.id.chatCallCard);
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) card.getLayoutParams();
        params.gravity = row.own ? Gravity.END : Gravity.START;
        card.setLayoutParams(params);
        boolean missed = "MISSED".equals(row.sender) || "FAILED".equals(row.sender);
        ImageView icon = view.findViewById(R.id.callDirection);
        icon.setImageResource(row.videoCall ? R.drawable.lucide_video : missed ? R.drawable.lucide_phone_missed
                : row.own ? R.drawable.lucide_phone_outgoing : R.drawable.lucide_phone_incoming);
        int color = context.getColor(missed ? R.color.luma_danger : R.color.luma_accent_text);
        icon.setBackgroundTintList(android.content.res.ColorStateList.valueOf(
                androidx.core.graphics.ColorUtils.setAlphaComponent(color,34)));
        icon.setColorFilter(color);
        view.<TextView>findViewById(R.id.callSummary).setText(row.videoCall ? R.string.chat_video_call : R.string.media_voice_call);
        view.<TextView>findViewById(R.id.callInfo).setText(context.getString(
                R.string.media_item_metadata, row.body, row.time));
        holder.date.setVisibility(position == 0 || !row.day.equals(item(position-1).day) ? View.VISIBLE : View.GONE);
        holder.date.setText(java.time.LocalDate.parse(row.day).format(java.time.format.DateTimeFormatter
                .ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(context.getResources()
                        .getConfiguration().getLocales().get(0))));
        card.setOnClickListener(v -> callback.accept(row.videoCall));
    }

    private int firstAfter(long id) {
        if (hasCalls) {
            for (int i = 0; i < rows.size(); i++) if (rows.get(i).id > id) return i;
            return rows.size();
        }
        int low = 0;
        int high = rows.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (rows.get(mid).id <= id) {
                low = mid + 1;
            } else {
                high = mid;
            }
        }
        return low;
    }

    int positionOf(long id) {
        if (id <= 0) return RecyclerView.NO_POSITION;
        if (hasCalls) {
            for (int i = rows.size()-1; i >= 0; i--) if (rows.get(i).id == id) return i;
            return RecyclerView.NO_POSITION;
        }
        int position = firstAfter(id) - 1;
        return position >= 0 && rows.get(position).id == id ? position : RecyclerView.NO_POSITION;
    }

    void highlight(long messageId) {
        int previous = positionOf(highlighted);
        highlighted = messageId;
        int selected = positionOf(messageId);
        if (previous != RecyclerView.NO_POSITION) notifyItemChanged(previous);
        if (selected != RecyclerView.NO_POSITION) notifyItemChanged(selected);
    }

    long messageIdAt(int position) {
        return position < 0 || position >= rows.size() ? 0 : Math.max(0, rows.get(position).id);
    }

    MessageRow message(long id) {
        int position = positionOf(id);
        return position == RecyclerView.NO_POSITION ? null : rows.get(position);
    }

    private MessageRow item(int position) {
        return position < rows.size() ? rows.get(position) : local.get(position - rows.size());
    }

    @Override
    public long getItemId(int position) {
        return item(position).id;
    }

    @Override
    public int getItemCount() {
        return rows.size() + local.size();
    }

    @Override
    public Holder onCreateViewHolder(ViewGroup parent, int type) {
        if (type == 1) return new Holder(LayoutInflater.from(parent.getContext())
                .inflate(R.layout.chat_item_call, parent, false));
        Holder holder = new Holder(LayoutInflater.from(parent.getContext())
                .inflate(R.layout.chat_item_message, parent, false));
        View.OnLongClickListener menu = view -> {
            int position = holder.getBindingAdapterPosition();
            if (actions == null || messageIdAt(position) <= 0) return false;
            actions.accept(rows.get(position));
            return true;
        };
        holder.bubble.setOnLongClickListener(menu);
        // Extend the compact badge down into the non-interactive timestamp, away from the message.
        holder.reactions.addOnLayoutChangeListener((view, left, top, right, bottom, l, t, r, b) -> {
            int target = view.getResources().getDimensionPixelSize(R.dimen.luma_touch_target);
            Rect bounds = new Rect(left, top, right, Math.max(bottom, top + target));
            holder.cluster.setTouchDelegate(new TouchDelegate(bounds, view));
        });
        holder.text.setOnLongClickListener(menu);
        holder.quote.setOnLongClickListener(menu);
        ViewCompat.replaceAccessibilityAction(holder.bubble, AccessibilityActionCompat.ACTION_LONG_CLICK,
                parent.getContext().getString(R.string.chat_message_actions), (view, args) -> menu.onLongClick(view));
        holder.reactions.setOnClickListener(view -> {
            long id = messageIdAt(holder.getBindingAdapterPosition());
            if (id > 0 && inspectReactions != null) inspectReactions.accept(id);
        });
        holder.quote.setOnClickListener(view -> {
            int position = holder.getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION || openOriginal == null) return;
            ChatReply selected = item(position).reply;
            if (selected != null) openOriginal.accept(selected.messageId);
        });
        ViewCompat.replaceAccessibilityAction(holder.quote, AccessibilityActionCompat.ACTION_CLICK,
                parent.getContext().getString(R.string.chat_reply_original), (view, args) -> view.performClick());
        return holder;
    }

    @Override
    public void onBindViewHolder(Holder holder, int position, List<Object> payloads) {
        if (getItemViewType(position) == 0 && !payloads.isEmpty() && payloads.get(0) == READ_STATUS) {
            bindStatus(holder, item(position));
        } else {
            onBindViewHolder(holder, position);
        }
    }

    @Override
    public void onBindViewHolder(Holder holder, int position) {
        MessageRow row = item(position);
        if (getItemViewType(position) == 1) {
            bindCall(holder, row, position);
            return;
        }
        int gravity = row.own ? Gravity.END : Gravity.START;
        LinearLayout.LayoutParams params = (LinearLayout.LayoutParams) holder.cluster.getLayoutParams();
        if (params.gravity != gravity) {
            params.gravity = gravity;
            holder.cluster.setLayoutParams(params);
        }
        holder.cluster.setGravity(gravity);
        holder.bubble.setBackgroundResource(row.canPlay() ? R.drawable.voice_bubble
                : row.own ? R.drawable.chat_bubble_outgoing : R.drawable.chat_bubble_incoming);
        Context context = holder.itemView.getContext();
        holder.itemView.setBackgroundColor(row.id == highlighted
                ? context.getColor(R.color.luma_tint) : android.graphics.Color.TRANSPARENT);
        boolean newDay = !row.day.isEmpty() && (position == 0 || !row.day.equals(item(position - 1).day));
        holder.date.setVisibility(newDay ? View.VISIBLE : View.GONE);
        if (newDay) {
            java.time.LocalDate day = java.time.LocalDate.parse(row.day);
            holder.date.setText(day.equals(java.time.LocalDate.now()) ? context.getString(R.string.message_today)
                    : day.format(java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
                            .withLocale(context.getResources().getConfiguration().getLocales().get(0))));
        }
        holder.sender.setVisibility(showSenders && !row.own ? View.VISIBLE : View.GONE);
        holder.sender.setText(row.sender);
        holder.text.setTextColor(context.getColor(row.own ? R.color.chat_outgoing_text : R.color.luma_text));
        bindContact(holder, row);
        holder.text.setText(row.contact == null ? row.body : null);
        holder.text.setVisibility(row.contact != null || row.canPlay()
                || (!row.attachments.isEmpty() && row.body.isBlank()) ? View.GONE : View.VISIBLE);
        holder.time.setTextColor(context.getColor(R.color.luma_secondary));
        holder.time.setText(row.time);
        holder.forwarded.setVisibility(row.forwardedBy == null ? View.GONE : View.VISIBLE);
        holder.forwarded.setTextColor(context.getColor(row.own ? R.color.chat_outgoing_metadata : R.color.luma_secondary));
        holder.forwarded.setText(row.forwardedBy == null ? null : context.getString(R.string.chat_forwarded_by,
                row.forwardedBy.isBlank() ? context.getString(R.string.chat_reply_unknown) : row.forwardedBy));
        String label = reactions.label(row.id);
        if (label.isEmpty()) holder.cluster.setTouchDelegate(null);
        holder.reactions.setVisibility(label.isEmpty() ? View.GONE : View.VISIBLE);
        holder.reactions.setText(label);
        holder.reactions.setContentDescription(label.isEmpty() ? null : context.getString(R.string.chat_reaction_view, label));
        if (translation != null) translation.bind(holder.itemView, row.id, row.own);
        bindAttachment(holder, row);
        bindStatus(holder, row);
        bindQuote(holder, row.reply);
        boolean canAct = row.id > 0 && actions != null;
        holder.bubble.setLongClickable(canAct);
        holder.quote.setLongClickable(canAct);
        if (row.canPlay()) {
            if (holder.voice == null) {
                holder.voice = holder.itemView.<android.view.ViewStub>findViewById(R.id.voiceStub).inflate();
            }
            holder.voice.setVisibility(View.VISIBLE);
            playVoice.bind(holder.voice, row);
        } else if (holder.voice != null) {
            playVoice.unbind(holder.voice);
            holder.voice.setVisibility(View.GONE);
        }
    }

    private void bindContact(Holder holder, MessageRow row) {
        ContactCard contact = row.contact;
        if (holder.card != null) clearContact(holder.card);
        if (contact == null) return;
        if (holder.card == null) {
            holder.card = holder.itemView.<android.view.ViewStub>findViewById(R.id.chatContactStub).inflate();
        }
        View card = holder.card;
        Context context = card.getContext();
        card.setVisibility(View.VISIBLE);
        TextView name = card.findViewById(R.id.chatContactName);
        name.setTextColor(context.getColor(row.own ? R.color.chat_outgoing_text : R.color.luma_text));
        card.<TextView>findViewById(R.id.chatContactLabel).setTextColor(context.getColor(
                row.own ? R.color.chat_outgoing_metadata : R.color.luma_secondary));
        if (thumbnails != null) thumbnails.contact(card, contact);
        else {
            name.setText(contact.name);
            ImageView avatar = card.findViewById(R.id.chatContactAvatar);
            avatar.setImageDrawable(new InitialsDrawable(contact.name));
            avatar.setVisibility(View.VISIBLE);
        }
        card.setOnClickListener(v -> {
            int position = holder.getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION || item(position).id != row.id) return;
            context.startActivity(contact.id == userId
                    ? new android.content.Intent(context, com.example.chatapp.auth.ProfileActivity.class)
                    : PublicProfileActivity.forUser(context, contact.id));
        });
        card.setOnLongClickListener(v -> holder.bubble.performLongClick());
    }

    private static void clearContact(View card) {
        card.setTag(null);
        ChatThumbnails.clear(card.findViewById(R.id.chatContactAvatar));
        card.setOnClickListener(null);
        card.setOnLongClickListener(null);
        card.setVisibility(View.GONE);
    }

    private void bindAttachment(Holder holder, MessageRow row) {
        LinearLayout container = holder.files;
        clearImages(container);
        while (container.getChildCount() > row.attachments.size()) {
            container.removeViewAt(container.getChildCount() - 1);
        }
        for (int i = 0; i < row.attachments.size(); i++) {
            if (i == container.getChildCount()) {
                LayoutInflater.from(container.getContext()).inflate(R.layout.chat_item_attachment, container, true);
            }
            bindFile(holder, container.getChildAt(i), row, row.attachments.get(i));
        }
    }

    private static void clearImages(LinearLayout container) {
        for (int i = 0; i < container.getChildCount(); i++) {
            ChatThumbnails.clear(container.getChildAt(i).findViewById(R.id.chatMessageImage));
        }
    }

    private void bindFile(Holder holder, View item, MessageRow row, ChatAttachment file) {
        View attachment = item.findViewById(R.id.chatMessageAttachment);
        ImageView imageView = item.findViewById(R.id.chatMessageImage);
        ImageView icon = item.findViewById(R.id.chatMessageAttachmentIcon);
        TextView name = item.findViewById(R.id.chatMessageAttachmentName);
        TextView details = item.findViewById(R.id.chatMessageAttachmentAction);
        attachment.setVisibility(View.VISIBLE);
        boolean playable = row.draft == null && row.id > 0 && preview != null;
        View.OnClickListener open = playable ? view -> preview.accept(row, file) : null;
        View.OnLongClickListener reply = playable ? view -> holder.bubble.performLongClick() : null;
        for (View control : new View[]{attachment, imageView}) {
            control.setOnClickListener(open);
            control.setClickable(playable);
            control.setOnLongClickListener(reply);
            control.setLongClickable(playable);
        }
        Context context = holder.itemView.getContext();
        boolean image = "IMAGE".equals(file.type);
        boolean video = "VIDEO".equals(file.type);
        String label = context.getString(image ? R.string.chat_image : video ? R.string.chat_video : R.string.chat_file);
        icon.setImageResource(image ? R.drawable.lucide_image
                : video ? R.drawable.lucide_video : R.drawable.lucide_archive);
        icon.setColorFilter(holder.text.getCurrentTextColor());
        name.setTextColor(holder.text.getCurrentTextColor());
        boolean hasName = file.originalName != null && !file.originalName.isBlank();
        name.setText(hasName ? file.originalName : label);
        details.setTextColor(holder.forwarded.getCurrentTextColor());
        String size = file.sizeBytes > 0 ? Formatter.formatFileSize(context, file.sizeBytes) : "";
        details.setText(!hasName ? size : size.isEmpty() ? label
                : context.getString(R.string.media_item_metadata, label, size));
        if (thumbnails != null && row.draft == null && (image || video)) {
            imageView.setContentDescription(label);
            thumbnails.load(imageView, file.fileId, !file.thumbnailAvailable);
        }
    }

    @Override
    public void onViewRecycled(Holder holder) {
        if (holder.cluster != null) holder.cluster.clearAnimation();
        if (holder.voice != null) playVoice.unbind(holder.voice);
        if (holder.files != null) clearImages(holder.files);
        if (holder.card != null) clearContact(holder.card);
        super.onViewRecycled(holder);
    }

    private void bindQuote(Holder holder, ChatReply reply) {
        holder.quote.setVisibility(reply == null ? View.GONE : View.VISIBLE);
        if (reply == null) {
            holder.quoteSender.setText(null);
            holder.quotePreview.setText(null);
            return;
        }
        Context context = holder.itemView.getContext();
        String sender = reply.senderName;
        String preview = reply.preview;
        if (sender.isBlank() || preview.isBlank()) {
            // Media without text has a null preview. Resolve its label from this room's
            // timeline when available, without one GET per quoted message.
            int index = positionOf(reply.messageId);
            if (index != RecyclerView.NO_POSITION) {
                MessageRow original = rows.get(index);
                if (sender.isBlank()) sender = original.sender;
                if (preview.isBlank()) preview = original.preview();
            }
        }
        holder.quoteSender.setText(sender.isBlank() ? context.getString(R.string.chat_reply_unknown) : sender);
        holder.quotePreview.setText(preview.isBlank() ? context.getString(R.string.chat_file) : contactPreview(context, preview));
    }

    private void bindStatus(Holder holder, MessageRow row) {
        boolean delivered = row.own && row.delivery == MessageRow.Delivery.SENT;
        holder.delivery.setVisibility(delivered ? View.VISIBLE : View.GONE);
        holder.status.setVisibility(row.own && !delivered ? View.VISIBLE : View.GONE);
        boolean failed = row.delivery == MessageRow.Delivery.FAILED;
        holder.bubble.setOnClickListener(failed ? view -> {
            int position = holder.getBindingAdapterPosition();
            if (position != RecyclerView.NO_POSITION && item(position).draft == row.draft) {
                failedAction.accept(row.draft);
            }
        } : null);
        holder.bubble.setClickable(failed);
        holder.status.setTextColor(holder.itemView.getContext().getColor(
                failed ? R.color.luma_danger : R.color.luma_secondary));
        if (failed) {
            holder.status.setText(row.draft.failure == ChatOutbox.Failure.RETRYABLE
                    ? R.string.chat_failed_retry : R.string.chat_failed_details);
        } else if (row.delivery == MessageRow.Delivery.PENDING) {
            holder.status.setText(R.string.chat_message_sending);
        } else if (delivered) {
            boolean read = row.isRead(readThrough);
            Context context = holder.itemView.getContext();
            holder.delivery.setContentDescription(context.getString(
                    read ? R.string.chat_message_read : R.string.chat_message_sent));
            holder.delivery.setImageResource(read ? R.drawable.lucide_check_check : R.drawable.lucide_check);
            holder.delivery.setColorFilter(context.getColor(read ? R.color.luma_accent_text : R.color.luma_secondary));
        }
    }

    static final class Holder extends RecyclerView.ViewHolder {
        View voice, card;
        final LinearLayout cluster, files;
        final View bubble, quote;
        final ImageView delivery;
        final TextView text, time, date, sender, status, quoteSender, quotePreview, reactions, forwarded;

        Holder(View view) {
            super(view);
            cluster = view.findViewById(R.id.chatMessageCluster);
            bubble = view.findViewById(R.id.chatMessageBubble);
            reactions = view.findViewById(R.id.chatMessageReactions);
            forwarded = view.findViewById(R.id.chatForwardedBy);
            quote = view.findViewById(R.id.chatMessageQuote);
            quoteSender = view.findViewById(R.id.chatQuoteSender);
            quotePreview = view.findViewById(R.id.chatQuotePreview);
            files = view.findViewById(R.id.chatMessageAttachments);
            text = view.findViewById(R.id.chatMessageText);
            date = view.findViewById(R.id.chatMessageDate);
            time = view.findViewById(R.id.chatMessageTime);
            sender = view.findViewById(R.id.chatMessageSender);
            delivery = view.findViewById(R.id.chatDeliveryIcon);
            status = view.findViewById(R.id.chatMessageStatus);
        }
    }
}
