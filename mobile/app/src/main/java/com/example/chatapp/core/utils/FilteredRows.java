package com.example.chatapp.core.utils;

import androidx.recyclerview.widget.DiffUtil;
import androidx.recyclerview.widget.RecyclerView;
import java.util.List;

/** Filtered snapshots reuse the same row objects in source order. The new count is needed
 * synchronously for empty states, and a refreshed object must rebind its click listener. */
public final class FilteredRows {
    private FilteredRows() {}

    public static <T> void dispatch(RecyclerView.Adapter<?> adapter, List<T> before, List<T> after) {
        if (before.isEmpty()) {
            if (!after.isEmpty()) adapter.notifyItemRangeInserted(0, after.size());
        } else if (after.isEmpty()) {
            adapter.notifyItemRangeRemoved(0, before.size());
        } else {
            DiffUtil.calculateDiff(new DiffUtil.Callback() {
                @Override public int getOldListSize() { return before.size(); }
                @Override public int getNewListSize() { return after.size(); }
                @Override public boolean areItemsTheSame(int oldIndex, int newIndex) {
                    return before.get(oldIndex) == after.get(newIndex);
                }
                @Override public boolean areContentsTheSame(int oldIndex, int newIndex) {
                    return true; // Matching references are the same immutable snapshot.
                }
            }, false).dispatchUpdatesTo(adapter);
        }
    }
}
