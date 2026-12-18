package com.example.chatapp.media;

import android.content.res.Configuration;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDialogFragment;
import androidx.appcompat.widget.PopupMenu;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.example.chatapp.media.MediaGalleryState.Kind;
import com.example.chatapp.media.MediaGalleryState.Request;
import java.util.function.Consumer;
import org.json.JSONObject;

/** Bind the host's authenticated GET and optional binary source on each creation, including rotation. */
public final class MediaGalleryDialog extends AppCompatDialogFragment {
    private static final String TAG = "media.gallery";
    private static final String ACCOUNT = "media.account";
    private static final String CONVERSATION = "media.conversation";
    private static final String FILTER = "media.filter";

    /** The host runs GET on its session queue and delivers callbacks on the main thread. */
    public interface Loader {
        void get(String path, Consumer<JSONObject> success, Runnable failure);
    }

    private Loader loader;
    private MediaFileSource files;
    private MediaPreviewDialog preview;
    private MediaGalleryState gallery;
    private MediaGalleryAdapter adapter;
    private TextView title, count, empty;
    private EditText search;
    private Button more;

    public static void bind(FragmentActivity host, View trigger, long accountId, long conversationId, Loader loader) {
        bind(host, trigger, accountId, conversationId, loader, null);
    }

    public static void bind(FragmentActivity host, View trigger, long accountId, long conversationId,
                            Loader loader, MediaFileSource files) {
        FragmentManager manager = host.getSupportFragmentManager();
        MediaGalleryDialog restored = (MediaGalleryDialog) manager.findFragmentByTag(TAG);
        boolean valid = accountId > 0 && conversationId > 0 && loader != null
                && (files == null || files.active(accountId));
        if (restored != null) {
            Bundle args = restored.requireArguments();
            if (valid && args.getLong(ACCOUNT) == accountId && args.getLong(CONVERSATION) == conversationId) {
                restored.loader = loader;
                restored.files = files;
            } else {
                restored.dismissAllowingStateLoss();
            }
        }
        trigger.setEnabled(valid);
        trigger.setOnClickListener(valid ? view -> {
            if (host.isFinishing() || host.isDestroyed() || manager.isStateSaved()
                    || manager.findFragmentByTag(TAG) != null || (files != null && !files.active(accountId))) return;
            Bundle args = new Bundle();
            args.putLong(ACCOUNT, accountId);
            args.putLong(CONVERSATION, conversationId);
            MediaGalleryDialog dialog = new MediaGalleryDialog();
            dialog.setArguments(args);
            dialog.loader = loader;
            dialog.files = files;
            dialog.showNow(manager, TAG);
        } : null);
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setStyle(STYLE_NO_TITLE, R.style.Theme_ChatApp);
        Kind kind = state == null ? Kind.FILE : Kind.valueOf(state.getString(FILTER, Kind.FILE.name()));
        gallery = new MediaGalleryState(requireArguments().getLong(CONVERSATION), kind);
    }

    @NonNull @Override public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle state) {
        return inflater.inflate(R.layout.media_activity_file, container, false);
    }

    @Override public void onViewCreated(@NonNull View root, Bundle state) {
        super.onViewCreated(root, state);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        root.findViewById(R.id.backButton).setOnClickListener(view -> dismiss());
        title = root.findViewById(R.id.toolbarTitle);
        title.setOnClickListener(this::chooseType);
        View filter = root.findViewById(R.id.actionButton);
        filter.setVisibility(View.VISIBLE);
        filter.setContentDescription(getString(R.string.media_file_filter));
        filter.setOnClickListener(this::chooseType);
        if (getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE) {
            root.findViewById(R.id.mediaFileTitle).setVisibility(View.GONE);
        }
        count = root.findViewById(R.id.mediaFileCount);
        empty = root.findViewById(R.id.mediaFileEmpty);
        more = root.findViewById(R.id.mediaFileMore);
        more.setOnClickListener(view -> load());
        RecyclerView list = root.findViewById(R.id.mediaFileContainer);
        list.setLayoutManager(new LinearLayoutManager(requireContext()));
        adapter = new MediaGalleryAdapter(this::openPreview);
        list.setAdapter(adapter);
        search = root.findViewById(R.id.mediaFileSearch);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (isResumed()) render();
            }
        });
    }

    @Override public void onStart() {
        super.onStart();
        if (loader == null || (files != null && !files.active(requireArguments().getLong(ACCOUNT)))) {
            dismissAllowingStateLoss();
            return;
        }
        Window window = requireDialog().getWindow();
        if (window != null) window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        adapter.setSource(files);
        load();
    }

    private void openPreview(MediaGalleryState.Item item) {
        if (!isResumed() || files == null || !files.active(requireArguments().getLong(ACCOUNT))) return;
        closePreview();
        preview = new MediaPreviewDialog(requireContext(), files, item);
        preview.show();
    }

    private void closePreview() {
        if (preview != null) {
            preview.close();
            preview = null;
        }
    }

    private void chooseType(View anchor) {
        PopupMenu menu = new PopupMenu(requireContext(), anchor);
        for (Kind kind : Kind.values()) {
            menu.getMenu().add(label(kind)).setOnMenuItemClickListener(item -> {
                if (gallery.kind() != kind) {
                    gallery.reset(kind);
                    load();
                }
                return true;
            });
        }
        menu.show();
    }

    private static int label(Kind kind) {
        switch (kind) {
            case IMAGE: return R.string.media_image_generic;
            case VIDEO: return R.string.media_video_generic;
            case VOICE: return R.string.media_audio_generic;
            default: return R.string.media_document;
        }
    }

    private void load() {
        Request request = gallery.begin();
        if (request == null) return;
        render();
        loader.get(request.path, page -> {
            if (!gallery.current(request)) return;
            MediaGalleryPage.apply(gallery, request, page);
            render();
        }, () -> {
            if (!gallery.current(request)) return;
            gallery.fail(request);
            render();
        });
    }

    private void render() {
        title.setText(label(gallery.kind()));
        String query = search.getText().toString();
        var matches = gallery.matching(query);
        adapter.submit(matches);
        boolean loading = gallery.loading();
        boolean failed = gallery.failed();
        if (failed) closePreview();
        count.setText(failed ? "" : loading ? getString(R.string.media_file_loading)
                : query.isBlank() ? getString(R.string.media_file_loaded, gallery.count())
                : getString(R.string.media_file_matches, matches.size(), gallery.count()));
        empty.setVisibility(!loading && matches.isEmpty() ? View.VISIBLE : View.GONE);
        if (failed) empty.setText(R.string.media_file_load_failed);
        else if (gallery.count() == 0) empty.setText(R.string.media_file_empty_kind);
        else empty.setText(gallery.hasMore() ? R.string.media_file_no_loaded_match : R.string.media_no_file_match);
        more.setVisibility(failed || gallery.hasMore() ? View.VISIBLE : View.GONE);
        more.setEnabled(!loading);
        more.setText(failed ? R.string.media_file_retry : R.string.media_file_load_more);
    }

    @Override public void onSaveInstanceState(@NonNull Bundle out) {
        out.putString(FILTER, gallery.kind().name());
        super.onSaveInstanceState(out);
    }

    @Override public void onStop() {
        closePreview();
        gallery.reset(gallery.kind());
        if (adapter != null) {
            adapter.submit(java.util.List.of());
            adapter.setSource(null);
        }
        super.onStop();
    }

    @Override public void onDestroyView() {
        closePreview();
        if (adapter != null) adapter.close();
        adapter = null;
        title = count = empty = null;
        search = null;
        more = null;
        super.onDestroyView();
    }

    @Override public void onDetach() {
        loader = null;
        files = null;
        super.onDetach();
    }
}
