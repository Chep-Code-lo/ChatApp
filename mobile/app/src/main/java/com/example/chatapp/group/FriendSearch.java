package com.example.chatapp.group;

import android.net.Uri;
import android.os.SystemClock;
import androidx.lifecycle.ViewModel;
import com.example.chatapp.core.utils.FriendPhone;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Retains only the submitted query and its pages during configuration changes. */
public final class FriendSearch extends ViewModel {
    private Object owner;
    private final Map<Long, JSONObject> rows = new LinkedHashMap<>();
    private final Set<String> seen = new HashSet<>();
    private String term, cursor;
    private long retryAt;
    boolean failed;

    void bind(Object session) {
        if (owner != session) {
            reset(null);
            retryAt = 0;
            owner = session;
        }
    }

    void reset(String query) {
        term = query;
        cursor = null;
        rows.clear();
        seen.clear();
        failed = false;
    }

    boolean submitted(String text) { return text.equals(term); }
    boolean hasMore() { return cursor != null; }
    List<JSONObject> people() { return new ArrayList<>(rows.values()); }

    String path() {
        if (!FriendPhone.isComplete(term)) throw new IllegalArgumentException("Phone number required");
        return "/users/search?keyword=" + Uri.encode(term) + "&limit=50"
                + (cursor == null ? "" : "&cursor=" + Uri.encode(cursor));
    }

    void accept(JSONObject page) throws JSONException, IOException {
        if (page == null) throw new IOException("Missing search page");
        String next = page.isNull("nextCursor") ? null : page.getString("nextCursor");
        if (next != null && (next.isBlank() || seen.contains(next))) throw new IOException("Invalid cursor");
        JSONArray items = page.getJSONArray("items");
        Map<Long, JSONObject> additions = new LinkedHashMap<>();
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.getJSONObject(i);
            additions.put(item.getLong("userId"), item);
        }
        rows.putAll(additions);
        cursor = next;
        if (next != null) seen.add(next);
        failed = false;
    }

    void waitFor(int seconds) {
        retryAt = SystemClock.elapsedRealtime() + seconds * 1000L;
    }

    int waitSeconds() {
        return (int) Math.max(0, (retryAt - SystemClock.elapsedRealtime() + 999) / 1000);
    }
}
