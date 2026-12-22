package com.example.chatapp.group;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.example.chatapp.core.utils.FilteredRows;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;
import org.json.JSONObject;

final class GroupPersonAdapter extends RecyclerView.Adapter<GroupPersonAdapter.Holder> {
    private static final String OWNER = "people.owner";
    private static final String SELECTED = "people.selected";
    private final Map<Long, Person> people = new LinkedHashMap<>();
    private List<Person> visible = List.of();
    private final Set<Long> selected = new LinkedHashSet<>();
    private final Runnable changed;
    static final int MAX_MEMBERS = 256;
    private int capacity = Integer.MAX_VALUE;
    private boolean locked;
    private GroupActivity host;

    void setHost(GroupActivity host) { this.host = host; }
    private BiConsumer<Long, String> onUnfriend;

    void setOnUnfriend(BiConsumer<Long, String> listener) {
        onUnfriend = listener;
    }

    GroupPersonAdapter(Bundle state, long owner, Runnable changed) {
        this.changed = changed;
        if (canRestore(state, owner)) {
            long[] ids = state.getLongArray(SELECTED);
            if (ids != null) for (long id : ids) selected.add(id);
        }
    }

    static boolean canRestore(Bundle state, long owner) {
        return state != null && owner > 0 && state.getLong(OWNER, -1) == owner;
    }

    void save(Bundle state, long owner) {
        state.putLong(OWNER, owner);
        state.putLongArray(SELECTED, selected.stream().mapToLong(Long::longValue).toArray());
    }

    void submit(List<JSONObject> contacts, long owner, boolean friendsOnly, Set<Long> members) {
        boolean wasFull = full();
        int existing = members.size() + (members.contains(owner) ? 0 : 1);
        capacity = friendsOnly ? Math.max(0, MAX_MEMBERS - existing) : Integer.MAX_VALUE;
        people.clear();
        for (JSONObject contact : contacts) {
            long id = contact.optLong("userId");
            String name = contact.isNull("displayName") ? "" : contact.optString("displayName").strip();
            if (id <= 0 || id == owner || name.isEmpty()) continue;
            String relationship = contact.optString("relationship");
            int reason = 0;
            if (friendsOnly) {
                if (!"FRIEND".equals(relationship)) continue;
                if (members.contains(id)) reason = R.string.group_ui_already_member;
            } else {
                switch (relationship) {
                    case "NONE": break;
                    case "FRIEND": reason = R.string.group_ui_already_friends; break;
                    case "REQUEST_RECEIVED": reason = R.string.group_ui_request_received; break;
                    case "REQUEST_SENT": reason = R.string.group_ui_pending; break;
                    default: continue;
                }
            }
            people.put(id, new Person(id, name, contact.optLong("avatarFileId"), reason, !friendsOnly && "FRIEND".equals(relationship)));
        }
        // Restored IDs are usable only after the server confirms they are still eligible.
        selected.removeIf(id -> !people.containsKey(id) || people.get(id).reason != 0);
        if (selected.size() > capacity) selected.retainAll(selection().subList(0, capacity));
        filter("");
        if (wasFull != full()) notifyItemRangeChanged(0, visible.size());
    }

    void filter(String keyword) {
        String term = keyword.strip().toLowerCase(Locale.ROOT);
        List<Person> previous = visible;
        visible = new ArrayList<>();
        for (Person person : people.values()) {
            if (person.name.toLowerCase(Locale.ROOT).contains(term)) visible.add(person);
        }
        FilteredRows.dispatch(this, previous, visible);
    }

    void lock(boolean value) {
        if (locked == value) return;
        locked = value;
        if (!visible.isEmpty()) notifyItemRangeChanged(0, visible.size(), "lock");
    }

    List<Long> selection() {
        return new ArrayList<>(selected);
    }

    String name(long id) {
        return people.get(id).name;
    }

    boolean full() {
        return selected.size() >= capacity;
    }

    private boolean selectable(Person person) {
        return !locked && person.reason == 0 && (!full() || selected.contains(person.id));
    }

    void remove(long id) {
        boolean wasFull = full();
        if (!locked && selected.remove(id)) {
            int index = visible.indexOf(people.get(id));
            if (index >= 0) notifyItemChanged(index);
            if (wasFull) notifyItemRangeChanged(0, visible.size(), "limit");
            changed.run();
        }
    }

    @NonNull @Override public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        return new Holder(LayoutInflater.from(parent.getContext()).inflate(R.layout.group_item_person, parent, false));
    }

    @Override public void onBindViewHolder(@NonNull Holder holder, int position,
                                             @NonNull List<Object> payloads) {
        if (payloads.isEmpty()) {
            onBindViewHolder(holder, position);
        } else {
            holder.check.setEnabled(selectable(visible.get(position)));
            holder.remove.setEnabled(!locked);
        }
    }

    @Override public void onBindViewHolder(@NonNull Holder holder, int position) {
        Person person = visible.get(position);
        holder.name.setText(person.name);
        if (host != null) host.bindPerson(holder.itemView.findViewById(R.id.groupPersonAvatar),
                person.name, person.avatarId, person.id);
        holder.status.setVisibility(person.reason == 0 ? View.GONE : View.VISIBLE);
        if (person.reason != 0) holder.status.setText(person.reason);
        holder.check.setContentDescription(holder.itemView.getContext().getString(R.string.group_ui_select_person, person.name));
        holder.check.setOnCheckedChangeListener(null);
        holder.check.setChecked(selected.contains(person.id));
        holder.check.setEnabled(selectable(person));
        boolean removable = person.friend && onUnfriend != null;
        holder.check.setVisibility(removable ? View.GONE : View.VISIBLE);
        holder.remove.setVisibility(removable ? View.VISIBLE : View.GONE);
        holder.remove.setEnabled(!locked);
        holder.remove.setOnClickListener(removable ? view -> {
            int index = holder.getBindingAdapterPosition();
            if (!locked && index != RecyclerView.NO_POSITION && visible.get(index) == person) {
                onUnfriend.accept(person.id, person.name);
            }
        } : null);
        holder.check.setOnCheckedChangeListener((box, checked) -> {
            int index = holder.getBindingAdapterPosition();
            if (locked || person.reason != 0 || index == RecyclerView.NO_POSITION || visible.get(index) != person) return;
            boolean wasFull = full();
            if (checked && wasFull) {
                box.setChecked(false);
                return;
            }
            if (checked) selected.add(person.id);
            else selected.remove(person.id);
            if (wasFull != full()) notifyItemRangeChanged(0, visible.size(), "limit");
            changed.run();
        });
        holder.itemView.setOnClickListener(view -> {
            if (holder.check.isEnabled()) holder.check.performClick();
        });
    }

    @Override public int getItemCount() {
        return visible.size();
    }

    private static final class Person {
        final long id;
        final String name;
        final long avatarId;
        final int reason;
        final boolean friend;

        Person(long id, String name, long avatarId, int reason, boolean friend) {
            this.avatarId = avatarId;
            this.id = id;
            this.name = name;
            this.reason = reason;
            this.friend = friend;
        }
    }

    static final class Holder extends RecyclerView.ViewHolder {
        final TextView name, status;
        final CheckBox check;
        final View remove;

        Holder(View row) {
            super(row);
            name = row.findViewById(R.id.groupPersonName);
            status = row.findViewById(R.id.groupPersonHandle);
            check = row.findViewById(R.id.groupPersonCheck);
            remove = row.findViewById(R.id.groupPersonRemoveButton);
            remove.setContentDescription(row.getContext().getString(R.string.group_contact_remove));
            ((ImageView) row.findViewById(R.id.groupPersonAvatar)).setImageResource(R.drawable.lucide_user);
        }
    }
}
