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
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;
import com.example.chatapp.media.MediaGalleryState.Kind;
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
        void get(String path, Consumer<JSONObject> success, java.util.function.IntConsumer failure);
    }

    private Loader loader;
    private MediaFileSource files;
    private MediaPreviewDialog preview;
    private MediaGalleryModel model;
    private MediaGalleryState gallery;
    private MediaGalleryAdapter adapter;
    private TextView title, count, empty;
    private EditText search;
    private Button more;

    private static MediaGalleryDialog create(long accountId, long conversationId) {
        Bundle args = new Bundle();
        args.putLong(ACCOUNT, accountId);
        args.putLong(CONVERSATION, conversationId);
        MediaGalleryDialog dialog = new MediaGalleryDialog();
        dialog.setArguments(args);
        return dialog;
    }

    public static void bind(FragmentActivity host, View trigger, long accountId, long conversationId, Loader loader) {
        bind(host, trigger, accountId, conversationId, loader, null);
    }

    public static void bind(FragmentActivity host, View trigger, long accountId, long conversationId,
                            Loader loader, MediaFileSource files) {
        bind(host, trigger, accountId, conversationId, loader, files, null);
    }

    public static void bind(FragmentActivity host, View trigger, long accountId, long conversationId,
                            Loader loader, MediaFileSource files, Runnable links) {
        FragmentManager manager = host.getSupportFragmentManager();
        MediaGalleryDialog restored = (MediaGalleryDialog) manager.findFragmentByTag(TAG);
        boolean valid = accountId > 0 && conversationId > 0 && (loader != null || files != null)
                && (files == null || files.active(accountId));
        if (restored != null) {
            Bundle args = restored.requireArguments();
            if (valid && args.getLong(ACCOUNT) == accountId && args.getLong(CONVERSATION) == conversationId
                    && restored.model.sameSession(files)) {
                restored.rebind(loader, files);
            } else {
                restored.clear();
                restored.dismissAllowingStateLoss();
            }
        }
        trigger.setEnabled(valid);
        trigger.setOnClickListener(valid ? view -> {
            if (host.isFinishing() || host.isDestroyed() || manager.isStateSaved()
                    || manager.findFragmentByTag(TAG) != null || (files != null && !files.active(accountId))) return;
            Consumer<Kind> open = kind -> {
                if (manager.isStateSaved() || manager.findFragmentByTag(TAG) != null
                        || (files != null && !files.active(accountId))) return;
                MediaGalleryDialog dialog = create(accountId, conversationId);
                dialog.requireArguments().putString(FILTER, kind.name());
                dialog.loader = loader;
                dialog.files = files;
                dialog.showNow(manager, TAG);
            };
            if (links == null) {
                open.accept(Kind.FILE);
                return;
            }
            PopupMenu menu = new PopupMenu(host, view);
            menu.getMenu().add(R.string.shared_files).setOnMenuItemClickListener(i -> { open.accept(Kind.FILE); return true; });
            menu.getMenu().add(R.string.shared_images).setOnMenuItemClickListener(i -> { open.accept(Kind.IMAGE); return true; });
            menu.getMenu().add(R.string.shared_links).setOnMenuItemClickListener(i -> { links.run(); return true; });
            int width = host.getResources().getConfiguration().screenWidthDp;
            if (width < 420) menu.getMenu().add(R.string.chat_video_call).setOnMenuItemClickListener(i ->
                    host.findViewById(R.id.chatVideoButton).performClick());
            if (width < 355) menu.getMenu().add(R.string.chat_call).setOnMenuItemClickListener(i ->
                    host.findViewById(R.id.chatCallButton).performClick());
            menu.show();
        } : null);
    }

    private void rebind(Loader loader, MediaFileSource files) {
        if (this.loader == loader && this.files == files) return;
        if (loader != null || this.loader != null) clear();
        this.loader = loader;
        this.files = files;
        if (isResumed()) {
            adapter.setSource(files);
            load();
        }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setStyle(STYLE_NO_TITLE, R.style.Theme_ChatApp);
        Kind kind = Kind.valueOf((state == null ? requireArguments() : state).getString(FILTER, Kind.FILE.name()));
        model = new ViewModelProvider(this).get(MediaGalleryModel.class);
        gallery = model.start(requireArguments().getLong(CONVERSATION), kind, files);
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
        adapter.setStateRestorationPolicy(RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY);
        list.setAdapter(adapter);
        list.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override public void onScrolled(@NonNull RecyclerView view, int dx, int dy) {
                if (dy > 0 && !view.canScrollVertically(1)) view.post(() -> {
                    if (adapter != null && isResumed() && gallery.hasMore()
                            && !gallery.loading() && !gallery.failed()) load();
                });
            }
        });
        search = root.findViewById(R.id.mediaFileSearch);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                if (isResumed()) render();
            }
        });
        model.pages.observe(getViewLifecycleOwner(), ignored -> render());
    }

    @Override public void onStart() {
        super.onStart();
        if (!checkAccess()) return;
        Window window = requireDialog().getWindow();
        if (window != null) window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        adapter.setSource(files);
        if (gallery.needsFirstPage()) load();
        else render();
    }

    private boolean checkAccess() {
        if (!isAdded() || adapter == null) return false;
        boolean valid = files != null ? files.active(requireArguments().getLong(ACCOUNT)) : loader != null;
        if (valid) return true;
        clear();
        dismissAllowingStateLoss();
        return false;
    }

    private void openPreview(MediaGalleryState.Item item) {
        if (!isResumed() || !checkAccess() || files == null) return;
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
                    model.reset(kind);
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
        if (checkAccess()) model.load(files, loader);
    }

    private void render() {
        if (!checkAccess()) return;
        title.setText(label(gallery.kind()));
        String query = search.getText().toString();
        var matches = gallery.matching(query);
        adapter.submit(matches);
        boolean loading = gallery.loading();
        boolean failed = gallery.failed();
        if (failed) closePreview();
        count.setText(failed ? "" : loading ? getString(R.string.media_file_loading)
                : query.isBlank() ? getString(R.string.media_file_loaded, gallery.count())
                : getResources().getQuantityString(R.plurals.media_file_matches,
                        gallery.count(), matches.size(), gallery.count()));
        empty.setVisibility(!loading && matches.isEmpty() ? View.VISIBLE : View.GONE);
        if (failed && model.failureStatus() == 401) empty.setText(R.string.media_preview_session);
        else if (failed && (model.failureStatus() == 403 || model.failureStatus() == 404)) {
            empty.setText(R.string.media_gallery_denied);
        } else if (failed) empty.setText(R.string.media_file_load_failed);
        else if (gallery.count() == 0) empty.setText(R.string.media_file_empty_kind);
        else empty.setText(gallery.hasMore() ? R.string.media_file_no_loaded_match : R.string.media_no_file_match);
        int status = model.failureStatus();
        boolean retryable = status == 0 || status == 408 || status == 429 || status >= 500;
        more.setVisibility((failed ? retryable : gallery.hasMore()) ? View.VISIBLE : View.GONE);
        more.setEnabled(!loading);
        more.setText(failed ? R.string.media_file_retry : R.string.media_file_load_more);
    }

    @Override public void onSaveInstanceState(@NonNull Bundle out) {
        out.putString(FILTER, gallery.kind().name());
        super.onSaveInstanceState(out);
    }

    private void clear() {
        closePreview();
        model.reset(gallery.kind());
        if (adapter != null) {
            adapter.submit(java.util.List.of());
            adapter.setSource(null);
        }
    }

    @Override public void onStop() {
        // A session-scoped request can survive rotation. A host-managed loader cannot.
        if (loader == null && files != null && requireActivity().isChangingConfigurations()) {
            closePreview();
            adapter.setSource(null);
        } else {
            clear();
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
