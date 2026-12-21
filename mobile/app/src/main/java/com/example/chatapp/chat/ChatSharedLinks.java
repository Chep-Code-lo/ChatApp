package com.example.chatapp.chat;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.util.Patterns;
import android.view.View;
import android.view.LayoutInflater;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import android.text.Editable;
import android.text.TextWatcher;
import androidx.annotation.NonNull;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import java.util.ArrayList;
import java.util.Locale;
import android.widget.Button;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatDialog;
import com.example.chatapp.R;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import org.json.JSONObject;

final class ChatSharedLinks {
    interface Loader {
        void load(String before, Consumer<Page> success, Runnable failure);
    }

    static final class Page {
        final Set<String> urls = new LinkedHashSet<>();
        final String next;

        Page(ChatHistoryPage history) {
            next = history.next;
            for (JSONObject message : history.messages) {
                String text = message.optString("text", "");
                Matcher matches = Patterns.WEB_URL.matcher(text);
                while (matches.find()) {
                    String raw = matches.group().replaceFirst("[.,;!?]+$", "");
                    // Android can stop just before a trailing slash at a word boundary.
                    if (matches.end() < text.length() && text.charAt(matches.end()) == '/') raw += "/";
                    if (!raw.contains("://")) raw = "https://" + raw;
                    Uri uri = Uri.parse(raw).normalizeScheme();
                    if (("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()))
                            && uri.getHost() != null && uri.getUserInfo() == null) urls.add(uri.toString());
                }
            }
        }
    }

    private final AppCompatDialog dialog;
    private final Loader loader;
    private final Set<String> seen = new LinkedHashSet<>();
    private final Set<String> cursors = new LinkedHashSet<>();
    private final ArrayList<String> visible = new ArrayList<>();
    private final LinkAdapter rows = new LinkAdapter();
    private final Button more;
    private final TextView count, empty;
    private final EditText search;
    private String before;
    private boolean loading, failed, finished;

    ChatSharedLinks(Context context, Loader loader) {
        this.loader = loader;
        dialog = new AppCompatDialog(context, R.style.Theme_ChatApp);
        dialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE);
        View root = LayoutInflater.from(dialog.getContext()).inflate(R.layout.media_activity_file, null);
        dialog.setContentView(root);
        ViewCompat.setOnApplyWindowInsetsListener(root, (v, insets) -> {
            var bars = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        root.findViewById(R.id.backButton).setOnClickListener(v -> dismiss());
        root.findViewById(R.id.actionButton).setVisibility(View.GONE);
        ((TextView) root.findViewById(R.id.toolbarTitle)).setText(R.string.shared_links);
        ((TextView) root.findViewById(R.id.mediaFileTitle)).setText(R.string.links_heading);
        more = root.findViewById(R.id.mediaFileMore);
        count = root.findViewById(R.id.mediaFileCount);
        empty = root.findViewById(R.id.mediaFileEmpty);
        search = root.findViewById(R.id.mediaFileSearch);
        search.setHint(R.string.links_search);
        RecyclerView list = root.findViewById(R.id.mediaFileContainer);
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setAdapter(rows);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView v, int dx, int dy) {
                if (dy > 0 && !v.canScrollVertically(1)) v.post(() -> {
                    if (!failed) load(3);
                });
            }
        });
        more.setOnClickListener(v -> load(3));
        search.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) {
                visible.clear();
                for (String url : seen) if (matches(url)) visible.add(url);
                rows.notifyDataSetChanged();
                render();
            }
        });
    }

    void show() {
        dialog.show();
        dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        load(3);
    }

    private boolean matches(String url) {
        return url.toLowerCase(Locale.ROOT).contains(search.getText().toString().strip().toLowerCase(Locale.ROOT));
    }

    private void load(int remaining) {
        if (!dialog.isShowing() || loading || finished) return;
        loading = true;
        failed = false;
        render();
        loader.load(before, page -> {
            if (!dialog.isShowing()) return;
            loading = false;
            if (page.next != null && !cursors.add(page.next)) {
                failed = true;
                render();
                return;
            }
            int start = visible.size();
            for (String url : page.urls) if (seen.add(url) && matches(url)) visible.add(url);
            before = page.next;
            finished = before == null;
            if (visible.size() > start) rows.notifyItemRangeInserted(start, visible.size() - start);
            if (!finished && remaining > 1 && visible.size() - start < 12) load(remaining - 1);
            else render();
        }, () -> {
            if (!dialog.isShowing()) return;
            loading = false;
            failed = true;
            render();
        });
    }

    private void render() {
        Context c = count.getContext();
        count.setText(failed ? c.getString(R.string.shared_error) : loading ? c.getString(R.string.media_file_loading)
                : search.getText().toString().isBlank() ? c.getString(R.string.links_count, seen.size())
                : c.getString(R.string.links_filtered, visible.size(), seen.size()));
        empty.setVisibility(!failed && !loading && visible.isEmpty() ? View.VISIBLE : View.GONE);
        empty.setText(!seen.isEmpty() ? R.string.links_missing : finished ? R.string.shared_none : R.string.shared_partial);
        more.setVisibility(finished ? View.GONE : View.VISIBLE);
        more.setEnabled(!loading);
        more.setText(failed ? R.string.media_file_retry : R.string.media_file_load_more);
    }

    private final class LinkAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
        @Override public int getItemCount() { return visible.size(); }

        @NonNull @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int type) {
            View row = LayoutInflater.from(parent.getContext()).inflate(R.layout.media_item_file, parent, false);
            ((ImageView) row.findViewById(R.id.mediaItemIcon)).setImageResource(R.drawable.chat_shared_link);
            ((TextView) row.findViewById(R.id.mediaItemMetadata)).setMaxLines(2);
            return new RecyclerView.ViewHolder(row) {};
        }

        @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
            String url = visible.get(position);
            Uri uri = Uri.parse(url);
            View row = holder.itemView;
            ((TextView) row.findViewById(R.id.mediaItemName)).setText(uri.getHost());
            ((TextView) row.findViewById(R.id.mediaItemMetadata)).setText(url);
            row.setOnClickListener(v -> {
                try {
                    v.getContext().startActivity(new Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE));
                } catch (ActivityNotFoundException | SecurityException ex) {
                    Toast.makeText(v.getContext(), R.string.shared_no_browser, Toast.LENGTH_SHORT).show();
                }
            });
        }
    }

    void dismiss() { dialog.dismiss(); }
}

