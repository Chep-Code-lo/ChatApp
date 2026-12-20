package com.example.chatapp.media;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.text.format.Formatter;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.PickVisualMediaRequest;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatDialogFragment;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.FragmentActivity;
import androidx.fragment.app.FragmentManager;
import androidx.lifecycle.ViewModelProvider;
import com.example.chatapp.R;
import com.example.chatapp.media.MediaPickerState.Phase;
import java.util.function.Consumer;

/** A single attachment per invocation. Chat owns message creation and retries after handoff. */
public final class MediaPickerDialog extends AppCompatDialogFragment {
    private static final String TAG = "media.picker";

    /** Use type and [fileId] for the message. Keep this ID and the same clientMessageId on send retry. */
    public static final class UploadedAttachment {
        public final long accountId, conversationId, sizeBytes;
        public final String fileId, type, originalName, mimeType;

        UploadedAttachment(long accountId, long conversationId, String fileId, MediaSelection item) {
            this.accountId = accountId;
            this.conversationId = conversationId;
            this.fileId = fileId;
            type = item.kind.name();
            originalName = item.name;
            mimeType = item.mime;
            sizeBytes = item.sizeBytes;
        }
    }

    public interface ChatPicker {
        void open(boolean visual);
    }

    private MediaPickerState model;
    private Binding binding;
    private final ActivityResultLauncher<PickVisualMediaRequest> visual = registerForActivityResult(
            new ActivityResultContracts.PickVisualMedia(), uri -> selected(uri, true));
    private final ActivityResultLauncher<String[]> document = registerForActivityResult(
            new ActivityResultContracts.OpenDocument() {
                @NonNull @Override public Intent createIntent(@NonNull Context context, @NonNull String[] types) {
                    return super.createIntent(context, types).addCategory(Intent.CATEGORY_OPENABLE);
                }
            }, uri -> selected(uri, false));

    /**
     * Call on every host creation, including rotation. Run the returned action from the attach button.
     * identity is stable for one login. The source must be session-scoped, with no Activity references.
     * The callback runs once on the main thread while the matching conversation is resumed.
     */
    public static Runnable bind(FragmentActivity host, Object identity, long accountId, long conversationId,
                                MediaFileSource files, Consumer<UploadedAttachment> onUploaded) {
        return bind(new Binding(host, identity, accountId, conversationId, files, onUploaded, false));
    }

    /** Chat launches the system picker directly. Only the preview is mounted in the conversation. */
    public static ChatPicker bindChat(FragmentActivity host, Object identity, long accountId, long conversationId,
                                      MediaFileSource files, Consumer<UploadedAttachment> onUploaded) {
        return bind(new Binding(host, identity, accountId, conversationId, files, onUploaded, false));
    }

    public static Runnable bindGroupPhoto(FragmentActivity host, Object identity, long accountId, long groupId,
                                          MediaFileSource files, Consumer<UploadedAttachment> onUploaded) {
        return bind(new Binding(host, identity, accountId, groupId, files, onUploaded, true));
    }

    private static Binding bind(Binding next) {
        MediaPickerDialog restored = (MediaPickerDialog) next.manager.findFragmentByTag(TAG);
        if (restored != null) {
            if (next.active() && restored.model.matches(next.identity, next.account, next.conversation)) {
                restored.binding = next;
            } else {
                restored.cancelPicker();
            }
        }
        return next;
    }

    private static final class Binding implements Runnable, ChatPicker {
        final FragmentActivity host;
        final FragmentManager manager;
        final Object identity;
        final long account, conversation;
        final MediaFileSource files;
        final Consumer<UploadedAttachment> callback;
        final boolean imageOnly;

        Binding(FragmentActivity host, Object identity, long account, long conversation,
                MediaFileSource files, Consumer<UploadedAttachment> callback, boolean imageOnly) {
            this.host = host;
            manager = host.getSupportFragmentManager();
            this.identity = identity;
            this.account = account;
            this.conversation = conversation;
            this.files = files;
            this.callback = callback;
            this.imageOnly = imageOnly;
        }

        boolean active() {
            return !host.isFinishing() && !host.isDestroyed() && identity != null && account > 0
                    && conversation > 0 && callback != null && files != null && files.active(account);
        }

        @Override public void open(boolean visual) {
            if (!active() || manager.isStateSaved() || manager.findFragmentByTag(TAG) != null
                    || !host.getLifecycle().getCurrentState().isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return;
            MediaPickerDialog picker = new MediaPickerDialog();
            picker.binding = this;
            manager.beginTransaction().add(R.id.chatAttachmentPreview, picker, TAG).commitNow();
            picker.pick(visual);
        }

        @Override public void run() {
            if (!active() || manager.isStateSaved() || manager.findFragmentByTag(TAG) != null) return;
            MediaPickerDialog picker = new MediaPickerDialog();
            picker.binding = this;
            picker.showNow(manager, TAG);
        }
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setStyle(STYLE_NO_TITLE, R.style.Theme_ChatApp);
        model = new ViewModelProvider(this).get(MediaPickerState.class);
        // A fresh process cannot prove ownership of an old picker grant or an in-flight upload.
        if (state == null && binding != null) model.start(binding.identity, binding.account, binding.conversation);
    }

    @NonNull @Override public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container, Bundle state) {
        return inflater.inflate(getShowsDialog() ? R.layout.media_activity_picker
                : R.layout.chat_attachment_preview, container, false);
    }

    @Override public void onViewCreated(@NonNull View root, Bundle state) {
        super.onViewCreated(root, state);
        if (getShowsDialog()) bindOptions(root);
        else {
            requireActivity().getOnBackPressedDispatcher().addCallback(getViewLifecycleOwner(),
                    new androidx.activity.OnBackPressedCallback(true) {
                        @Override public void handleOnBackPressed() { cancelPicker(); }
                    });
        }
        root.findViewById(R.id.mediaUploadDiscard).setOnClickListener(view -> {
            if (getShowsDialog()) model.discard();
            else cancelPicker();
        });
        bindUpload(root);
    }

    private void bindOptions(View root) {
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
            return insets;
        });
        // Chat supplies the destination and its own navigation.
        for (int id : new int[]{R.id.mediaTargetCard, R.id.mediaRecordButton, R.id.mediaCallButton,
                R.id.mediaPickerTabs}) {
            root.findViewById(id).setVisibility(View.GONE);
        }
        root.findViewById(R.id.backButton).setOnClickListener(view -> cancelPicker());
        root.findViewById(R.id.mediaGalleryButton).setOnClickListener(view -> pick(true));
        root.findViewById(R.id.mediaDocumentButton).setOnClickListener(view -> pick(false));
        root.findViewById(R.id.mediaFilesButton).setOnClickListener(view -> {
            if (!active()) cancelPicker();
            else if (isResumed() && model.phase.getValue() == Phase.CHOOSE) {
                MediaGalleryDialog.open(this, binding.account, binding.conversation);
            }
        });
    }

    private void bindUpload(View root) {
        root.findViewById(R.id.mediaUploadConfirm).setOnClickListener(view -> {
            if (active() && binding.imageOnly && model.selection != null
                    && model.selection.kind != MediaGalleryState.Kind.IMAGE) {
                model.discard();
                android.widget.Toast.makeText(requireContext(), R.string.media_upload_invalid,
                        android.widget.Toast.LENGTH_SHORT).show();
            } else if (active()) model.upload(binding.files);
            else cancelPicker();
        });
        model.phase.observe(getViewLifecycleOwner(), phase -> render(root, phase));
        model.progress.observe(getViewLifecycleOwner(), percent -> showProgress(root, percent));
    }

    private boolean active() {
        return binding != null && binding.active()
                && model.matches(binding.identity, binding.account, binding.conversation);
    }

    // A restored child must use the same login and conversation as the re-bound picker.
    MediaFileSource gallerySourceOrDismiss(long account, long conversation) {
        // A child dialog does not pause this fragment, so logout may not trigger another onResume.
        if (!active()) {
            cancelPicker();
            return null;
        }
        return model.phase.getValue() == Phase.CHOOSE
                && model.matches(binding.identity, account, conversation) ? binding.files : null;
    }

    @Override public void onStart() {
        super.onStart();
        if (!active()) {
            cancelPicker();
            return;
        }
        if (!getShowsDialog()) return;
        Window window = requireDialog().getWindow();
        if (window != null) window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }

    @Override public void onResume() {
        super.onResume();
        if (!active()) cancelPicker();
        else if (model.phase.getValue() == Phase.COMPLETE) requireView().post(this::deliver);
    }

    @Override public void onDestroyView() {
        if (!getShowsDialog() && getActivity() != null) {
            View bar = getActivity().findViewById(R.id.chatComposerBar);
            if (bar != null) bar.setVisibility(View.VISIBLE);
        }
        super.onDestroyView();
    }

    private void pick(boolean isVisual) {
        if (!active()) {
            cancelPicker();
            return;
        }
        if (!model.picking()) return;
        try {
            if (isVisual) {
                visual.launch(new PickVisualMediaRequest.Builder()
                        .setMediaType(binding.imageOnly ? ActivityResultContracts.PickVisualMedia.ImageOnly.INSTANCE
                                : ActivityResultContracts.PickVisualMedia.ImageAndVideo.INSTANCE).build());
            } else {
                document.launch(MediaSelection.documentTypes());
            }
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            model.pickerClosed(R.string.media_upload_no_picker);
        }
    }

    private void selected(Uri uri, boolean isVisual) {
        if (uri == null && !getShowsDialog()) cancelPicker();
        else if (active()) model.prepare(requireContext().getApplicationContext(), uri, isVisual, binding.files);
        else cancelPicker();
    }

    private void render(View root, Phase phase) {
        if (phase == Phase.CLOSED) return;
        if (!active()) {
            cancelPicker();
            return;
        }
        if (phase == Phase.COMPLETE) {
            root.post(this::deliver);
            return;
        }
        boolean options = phase == Phase.CHOOSE || phase == Phase.PICKING;
        if (getShowsDialog()) {
            root.<TextView>findViewById(R.id.toolbarTitle).setText(options
                    ? R.string.media_upload_choose : R.string.media_preview_title);
            root.findViewById(R.id.mediaPickerOptions).setVisibility(options ? View.VISIBLE : View.GONE);
        } else {
            if (options) {
                if (model.error != 0) {
                    android.widget.Toast.makeText(requireContext(),model.error,android.widget.Toast.LENGTH_SHORT).show();
                    cancelPicker();
                }
                return;
            }
            requireActivity().findViewById(R.id.chatComposerBar).setVisibility(View.GONE);
        }
        root.findViewById(R.id.mediaUploadPreview).setVisibility(options ? View.GONE : View.VISIBLE);
        if (options && binding.imageOnly) {
            root.<TextView>findViewById(R.id.toolbarTitle).setText(R.string.group_change_avatar);
            root.<TextView>findViewById(R.id.mediaGalleryLabel).setText(R.string.chat_image);
            root.findViewById(R.id.mediaGalleryButton).setContentDescription(getString(R.string.chat_image));
            root.findViewById(R.id.mediaDocumentButton).setVisibility(View.GONE);
            root.findViewById(R.id.mediaPickerRecents).setVisibility(View.GONE);
        }
        if (options) {
            TextView error = root.findViewById(R.id.mediaEmptyText);
            error.setVisibility(model.error == 0 ? View.GONE : View.VISIBLE);
            if (model.error != 0) error.setText(model.error);
            root.<ImageView>findViewById(R.id.mediaUploadImage).setImageDrawable(null);
            root.<TextView>findViewById(R.id.mediaUploadExcerpt).setText(null);
            return;
        }
        boolean loading = phase == Phase.PREPARING;
        boolean uploading = phase == Phase.UPLOADING;
        MediaSelection item = model.selection;
        ImageView image = root.findViewById(R.id.mediaUploadImage);
        TextView excerpt = root.findViewById(R.id.mediaUploadExcerpt);
        image.setVisibility(item != null && item.thumbnail != null ? View.VISIBLE : View.GONE);
        excerpt.setVisibility(item != null && item.excerpt != null ? View.VISIBLE : View.GONE);
        TextView name = root.findViewById(R.id.mediaUploadName);
        TextView info = root.findViewById(R.id.mediaUploadInfo);
        name.setText(item == null ? null : item.name);
        info.setText(item == null ? null : getString(R.string.media_upload_metadata,
                Formatter.formatShortFileSize(requireContext(), item.sizeBytes), item.mime));
        if (item != null) {
            image.setImageBitmap(item.thumbnail);
            excerpt.setText(item.excerpt);
        }
        ProgressBar bar = root.findViewById(R.id.mediaUploadProgress);
        bar.setVisibility(loading || uploading ? View.VISIBLE : View.GONE);
        bar.setIndeterminate(loading);
        TextView status = root.findViewById(R.id.mediaUploadStatus);
        status.setVisibility(phase == Phase.READY ? View.GONE : View.VISIBLE);
        if (loading) status.setText(R.string.media_preview_loading);
        else if (uploading) showProgress(root, model.progress.getValue());
        else if (model.error != 0) status.setText(model.error);
        Button confirm = root.findViewById(R.id.mediaUploadConfirm);
        confirm.setVisibility(phase == Phase.READY || phase == Phase.RETRY ? View.VISIBLE : View.GONE);
        confirm.setText(phase == Phase.RETRY ? R.string.media_file_retry
                : getShowsDialog() ? R.string.media_upload_confirm : R.string.chat_send);
        root.<Button>findViewById(R.id.mediaUploadDiscard).setText(uploading ? R.string.media_upload_cancel
                : loading ? R.string.common_cancel : R.string.media_upload_discard);
    }

    private void showProgress(View root, int percent) {
        if (model.phase.getValue() != Phase.UPLOADING) return;
        root.<ProgressBar>findViewById(R.id.mediaUploadProgress).setProgress(percent);
        root.<TextView>findViewById(R.id.mediaUploadStatus).setText(getString(R.string.media_upload_progress, percent));
    }

    private void deliver() {
        if (!isResumed() || getParentFragmentManager().isStateSaved() || model.phase.getValue() != Phase.COMPLETE) return;
        if (!active()) {
            cancelPicker();
            return;
        }
        Consumer<UploadedAttachment> callback = binding.callback;
        UploadedAttachment result = model.takeResult();
        dismiss();
        if (result != null) callback.accept(result);
    }

    private void cancelPicker() {
        model.close();
        dismissAllowingStateLoss();
    }

    @Override public void onCancel(@NonNull DialogInterface dialog) {
        model.close();
        super.onCancel(dialog);
    }

    @Override public void onDetach() {
        binding = null;
        super.onDetach();
    }
}
