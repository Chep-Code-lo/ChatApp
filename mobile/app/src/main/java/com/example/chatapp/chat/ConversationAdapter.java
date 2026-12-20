package com.example.chatapp.chat;

import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.ListAdapter;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.example.chatapp.core.utils.QuantityText;
import java.util.function.Consumer;

final class ConversationAdapter extends ListAdapter<ConversationRow, ConversationAdapter.Holder> {
    private static final DiffUtil.ItemCallback<ConversationRow> DIFF = new DiffUtil.ItemCallback<>() {
        @Override
        public boolean areItemsTheSame(ConversationRow oldRow, ConversationRow newRow) {
            return oldRow.key.equals(newRow.key);
        }

        @Override
        public boolean areContentsTheSame(ConversationRow oldRow, ConversationRow newRow) {
            return oldRow.sameContent(newRow);
        }
    };

    private final Consumer<ConversationRow> open;

    private final ChatActivity host;
    private final Consumer<ConversationRow> hold;

    ConversationAdapter(ChatActivity host, Consumer<ConversationRow> open, Consumer<ConversationRow> hold) {
        super(DIFF);
        this.host = host;
        this.hold = hold;
        this.open = open;
    }

    @Override
    public Holder onCreateViewHolder(ViewGroup parent, int type) {
        Holder holder = new Holder(LayoutInflater.from(parent.getContext())
                .inflate(R.layout.chat_item_conversation, parent, false));
        holder.itemView.setOnClickListener(view -> {
            int position = holder.getBindingAdapterPosition();
            if (position != RecyclerView.NO_POSITION) {
                open.accept(getItem(position));
            }
        });
        if (hold != null) holder.itemView.setOnLongClickListener(view -> {
            int position = holder.getBindingAdapterPosition();
            if (position == RecyclerView.NO_POSITION) return false;
            hold.accept(getItem(position));
            return true;
        });
        return holder;
    }

    @Override public void onViewDetachedFromWindow(Holder holder) {
        holder.itemView.clearAnimation();
        super.onViewDetachedFromWindow(holder);
    }

    @Override
    public void onBindViewHolder(Holder holder, int position) {
        ConversationRow row = getItem(position);
        if (row.source != ChatDirectoryQuery.Source.CONVERSATIONS) {
            host.bindPersonAvatar(holder.avatar, row.title, row.avatarId, row.profileUserId);
        } else if (row.type == ConversationRow.Type.GROUP) {
            host.bindGroupAvatar(holder.avatar, row.title, row.avatarId, row.id);
        } else {
            host.bindDirectAvatar(holder.avatar, row);
        }
        boolean calling = host instanceof CallsActivity;
        holder.itemView.findViewById(R.id.rowPhone).setVisibility(calling ? View.VISIBLE : View.GONE);
        holder.itemView.findViewById(R.id.rowDetails).setVisibility(calling ? View.GONE : View.VISIBLE);
        holder.title.setText(row.title);
        holder.preview.setText(row.preview);
        holder.preview.setVisibility(row.preview.isBlank() ? View.GONE : View.VISIBLE);
        holder.preview.setTextColor(host.getColor(row.unread > 0 ? R.color.luma_text : R.color.luma_secondary));
        holder.time.setText(row.time);
        holder.unread.setText(row.badge());
        holder.unread.setContentDescription(row.unread == 0 ? null
                : QuantityText.format(holder.itemView.getContext().getResources(), R.plurals.chat_unread_count, row.unread));
        holder.unread.setVisibility(row.unread > 0 ? View.VISIBLE : View.GONE);
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final ImageView avatar;
        final TextView title, preview, time, unread;

        Holder(View view) {
            super(view);
            title = view.findViewById(R.id.chatRowName);
            preview = view.findViewById(R.id.chatRowPreview);
            time = view.findViewById(R.id.chatRowTime);
            unread = view.findViewById(R.id.chatRowUnread);
            avatar = view.findViewById(R.id.chatRowAvatar);
        }
    }
}
