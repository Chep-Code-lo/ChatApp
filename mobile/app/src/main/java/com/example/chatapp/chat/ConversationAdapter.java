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

    ConversationAdapter(Consumer<ConversationRow> open) {
        super(DIFF);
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
        return holder;
    }

    @Override
    public void onBindViewHolder(Holder holder, int position) {
        ConversationRow row = getItem(position);
        boolean group = row.type == ConversationRow.Type.GROUP;
        holder.avatar.setImageResource(group ? R.drawable.lucide_users : R.drawable.lucide_user);
        holder.avatar.setContentDescription(holder.itemView.getContext().getString(
                group ? R.string.group_ui_avatar_description : R.string.chat_contact_photo));
        holder.title.setText(row.title);
        holder.preview.setText(row.preview);
        holder.time.setText(row.time);
        holder.unread.setText(row.badge());
        holder.unread.setContentDescription(row.unread == 0 ? null
                : holder.itemView.getContext().getString(R.string.chat_unread_count, row.unread));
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
