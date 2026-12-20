package com.example.chatapp.media;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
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
import com.example.chatapp.core.utils.FilteredRows;
import com.example.chatapp.media.MediaGalleryState.Item;
import java.io.File;
import java.io.IOException;
import java.text.DateFormat;
import java.util.Date;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class MediaGalleryAdapter extends RecyclerView.Adapter<MediaGalleryAdapter.Row> {
    private final DateFormat date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ThreadPoolExecutor thumbnails = new ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(24));
    private final Map<Row, Thumbnail> pending = new IdentityHashMap<>();
    private final Consumer<Item> open;
    private MediaFileSource source;
    private List<Item> visible = List.of();

    MediaGalleryAdapter(Consumer<Item> open) {
        this.open = open;
        thumbnails.allowCoreThreadTimeOut(true);
    }

    void setSource(MediaFileSource value) {
        if (source == value) return;
        cancelAll();
        source = value;
        if (!visible.isEmpty()) notifyItemRangeChanged(0, visible.size());
    }

    void submit(List<Item> items) {
        if (visible.equals(items)) return;
        int previous = visible.size();
        boolean append = items.size() > previous && items.subList(0, previous).equals(visible);
        List<Item> before = visible;
        visible = items;
        if (append) notifyItemRangeInserted(previous, items.size() - previous);
        else FilteredRows.dispatch(this, before, visible);
    }

    @NonNull @Override public Row onCreateViewHolder(@NonNull ViewGroup parent, int type) {
        return new Row(LayoutInflater.from(parent.getContext()).inflate(R.layout.media_item_file, parent, false));
    }

    @Override public void onBindViewHolder(@NonNull Row row, int position) {
        cancel(row);
        Item item = visible.get(position);
        Context context = row.itemView.getContext();
        row.thumbnail.setImageDrawable(null);
        row.itemView.setOnClickListener(source == null ? null : view -> {
            int current = row.getBindingAdapterPosition();
            if (current >= 0 && current < visible.size() && visible.get(current) == item) open.accept(item);
        });
        row.itemView.setClickable(source != null);
        row.itemView.setFocusable(source != null);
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
        if (source != null && item.thumbnailAvailable) {
            Thumbnail job = new Thumbnail(row, item, source.new Download());
            pending.put(row, job);
            try {
                thumbnails.execute(job);
            } catch (RejectedExecutionException busy) {
                cancel(row); // Retain the type icon when all slots are occupied.
            }
        }
    }

    @Override public void onViewRecycled(@NonNull Row row) {
        cancel(row);
        row.thumbnail.setImageDrawable(null);
        row.itemView.setOnClickListener(null);
        super.onViewRecycled(row);
    }

    private void cancel(Row row) {
        Thumbnail job = pending.remove(row);
        if (job != null) {
            job.download.cancel();
            thumbnails.remove(job);
        }
    }

    private void cancelAll() {
        for (Row row : List.copyOf(pending.keySet())) cancel(row);
    }

    void close() {
        cancelAll();
        thumbnails.shutdownNow();
        source = null;
    }

    private final class Thumbnail implements Runnable {
        final Row row;
        final Item item;
        final MediaFileSource.Download download;
        final Context app;

        Thumbnail(Row row, Item item, MediaFileSource.Download download) {
            this.row = row;
            this.item = item;
            this.download = download;
            app = row.itemView.getContext().getApplicationContext();
        }

        @Override public void run() {
            Bitmap decoded = null;
            File file = null;
            try {
                file = download.fetch(app.getCacheDir(), item, true);
                if (!download.cancelled()) decoded = MediaPreviewContent.image(file, 156);
            } catch (IOException | RuntimeException unavailable) {
                // A thumbnail may still be processing. Never download the original as a fallback.
            } finally {
                if (file != null) file.delete();
            }
            Bitmap bitmap = decoded;
            main.post(() -> {
                if (!pending.remove(row, this)) return;
                if (bitmap != null && !download.cancelled()) row.thumbnail.setImageBitmap(bitmap);
            });
        }
    }

    @Override public int getItemCount() { return visible.size(); }

    static final class Row extends RecyclerView.ViewHolder {
        final ImageView icon, thumbnail;
        final TextView name, meta;
        Row(View view) {
            super(view);
            icon = view.findViewById(R.id.mediaItemIcon);
            thumbnail = view.findViewById(R.id.mediaItemThumbnail);
            name = view.findViewById(R.id.mediaItemName);
            meta = view.findViewById(R.id.mediaItemMetadata);
        }
    }
}
