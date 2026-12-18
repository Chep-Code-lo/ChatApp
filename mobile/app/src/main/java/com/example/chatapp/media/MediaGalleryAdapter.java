package com.example.chatapp.media;

import android.content.Context;
import android.text.format.DateUtils;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.example.chatapp.media.MediaGalleryState.Item;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;

final class MediaGalleryAdapter extends RecyclerView.Adapter<MediaGalleryAdapter.Row> {
    private final DateFormat date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
    private List<Item> visible = List.of();

    void submit(List<Item> items) {
        if (visible.equals(items)) return;
        int previous = visible.size();
        boolean append = items.size() > previous && items.subList(0, previous).equals(visible);
        visible = items;
        if (append) notifyItemRangeInserted(previous, items.size() - previous);
        else notifyDataSetChanged();
    }

    @NonNull @Override public Row onCreateViewHolder(@NonNull ViewGroup parent, int type) {
        return new Row(LayoutInflater.from(parent.getContext()).inflate(R.layout.media_item_file, parent, false));
    }

    @Override public void onBindViewHolder(@NonNull Row row, int position) {
        Item item = visible.get(position);
        Context context = row.itemView.getContext();
        switch (item.kind) {
            case IMAGE: row.icon.setImageResource(R.drawable.lucide_image); break;
            case VIDEO: row.icon.setImageResource(R.drawable.lucide_video); break;
            case VOICE: row.icon.setImageResource(R.drawable.lucide_mic); break;
            default: row.icon.setImageResource(R.drawable.lucide_archive);
        }
        row.name.setText(item.name);
        String size = Formatter.formatFileSize(context, item.sizeBytes);
        if (item.durationMs != null && item.durationMs >= 1000) {
            size = context.getString(R.string.media_item_metadata, size,
                    DateUtils.formatElapsedTime(item.durationMs / 1000));
        }
        row.meta.setText(context.getString(R.string.media_item_metadata, size, date.format(Date.from(item.createdAt))));
    }

    @Override public int getItemCount() { return visible.size(); }

    static final class Row extends RecyclerView.ViewHolder {
        final ImageView icon;
        final TextView name, meta;
        Row(View view) {
            super(view);
            icon = view.findViewById(R.id.mediaItemIcon);
            name = view.findViewById(R.id.mediaItemName);
            meta = view.findViewById(R.id.mediaItemMetadata);
        }
    }
}
