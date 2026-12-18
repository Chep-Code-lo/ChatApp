package com.example.chatapp.chat;

import android.content.Context;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.recyclerview.widget.RecyclerView;
import androidx.recyclerview.widget.SortedList;
import androidx.recyclerview.widget.SortedListAdapterCallback;
import com.example.chatapp.R;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;

final class MessageAdapter extends RecyclerView.Adapter<MessageAdapter.Holder> {
    private static final Object READ_STATUS = new Object();
    private final long userId;
    interface VoicePlayer {
        void play(long messageId, String fileId);
    }

    private final VoicePlayer playVoice;
    private long readThrough;
    private final SortedList<MessageRow> rows = new SortedList<>(MessageRow.class,
            new SortedListAdapterCallback<MessageRow>(this) {
                @Override
                public int compare(MessageRow left, MessageRow right) {
                    return Long.compare(left.id, right.id);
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

    MessageAdapter(long userId, VoicePlayer playVoice) {
        this.userId = userId;
        this.playVoice = playVoice;
        setHasStableIds(true);
    }

    void merge(Context context, List<JSONObject> page, long peerRead) {
        if (!page.isEmpty()) {
            MessageRow[] batch = new MessageRow[page.size()];
            for (int i = 0; i < batch.length; i++) {
                batch[i] = toRow(context, page.get(i));
            }
            if (batch.length == 1) {
                rows.add(batch[0]);
            } else {
                rows.addAll(batch, true);
            }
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
        JSONObject sender = message.optJSONObject("sender");
        boolean own = sender != null && sender.optLong("userId") == userId;
        String name = sender == null || sender.isNull("displayName") ? "" : sender.optString("displayName");
        JSONObject voice = voiceOf(message);
        String fileId = voice == null ? null : voice.optString("fileId", null);
        if (!VoiceSendState.validFileId(fileId)) fileId = null;
        boolean playable = voice != null && (fileId != null || voice == message.optJSONObject("voice"));
        return new MessageRow(message.optLong("messageId"), own, name, describe(context, message, false),
                ChatActivity.time(message.optString("createdAt")), playable, fileId);
    }

    private static JSONObject voiceOf(JSONObject message) {
        if (!"VOICE".equals(message.optString("type"))) return null;
        var files = message.optJSONArray("attachments");
        if (files == null || files.length() == 0) return message.optJSONObject("voice");
        JSONObject file = files.length() == 1 ? files.optJSONObject(0) : null;
        return file != null && "VOICE".equals(file.optString("kind")) ? file : null;
    }

    static String describe(Context context, JSONObject message, boolean preview) {
        String field = message.has("text") ? "text" : "originalText";
        String text = message.isNull(field) ? "" : message.optString(field);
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
            default: return text;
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

    private int firstAfter(long id) {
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
        int position = firstAfter(id) - 1;
        return position >= 0 && rows.get(position).id == id ? position : RecyclerView.NO_POSITION;
    }

    long messageIdAt(int position) {
        return position < 0 || position >= rows.size() ? 0 : rows.get(position).id;
    }

    @Override
    public long getItemId(int position) {
        return rows.get(position).id;
    }

    @Override
    public int getItemCount() {
        return rows.size();
    }

    @Override
    public Holder onCreateViewHolder(ViewGroup parent, int type) {
        return new Holder(LayoutInflater.from(parent.getContext())
                .inflate(R.layout.chat_item_message, parent, false));
    }

    @Override
    public void onBindViewHolder(Holder holder, int position, List<Object> payloads) {
        if (!payloads.isEmpty() && payloads.get(0) == READ_STATUS) {
            bindStatus(holder, rows.get(position));
        } else {
            onBindViewHolder(holder, position);
        }
    }

    @Override
    public void onBindViewHolder(Holder holder, int position) {
        MessageRow row = rows.get(position);
        int gravity = row.own ? Gravity.END : Gravity.START;
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) holder.cluster.getLayoutParams();
        if (params.gravity != gravity) {
            params.gravity = gravity;
            holder.cluster.setLayoutParams(params);
        }
        holder.cluster.setGravity(gravity);
        holder.bubble.setBackgroundResource(row.own ? R.drawable.chat_bubble_outgoing : R.drawable.chat_bubble_incoming);
        Context context = holder.itemView.getContext();
        holder.sender.setVisibility(row.own ? View.GONE : View.VISIBLE);
        holder.sender.setText(row.sender);
        holder.text.setTextColor(context.getColor(row.own ? R.color.chat_outgoing_text : R.color.luma_text));
        holder.text.setText(row.body);
        holder.time.setTextColor(context.getColor(row.own ? R.color.chat_outgoing_metadata : R.color.luma_secondary));
        holder.time.setText(row.time);
        bindStatus(holder, row);
        holder.text.setOnClickListener(row.canPlay() ? view -> playVoice.play(row.id, row.fileId) : null);
        holder.text.setClickable(row.canPlay());
    }

    private void bindStatus(Holder holder, MessageRow row) {
        holder.status.setVisibility(row.own ? View.VISIBLE : View.GONE);
        holder.status.setText(row.isRead(readThrough) ? R.string.chat_message_read : R.string.chat_message_sent);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final LinearLayout cluster;
        final View bubble;
        final TextView text, time, sender, status;

        Holder(View view) {
            super(view);
            cluster = view.findViewById(R.id.chatMessageCluster);
            bubble = view.findViewById(R.id.chatMessageBubble);
            text = view.findViewById(R.id.chatMessageText);
            time = view.findViewById(R.id.chatMessageTime);
            sender = view.findViewById(R.id.chatMessageSender);
            status = view.findViewById(R.id.chatMessageStatus);
        }
    }
}
