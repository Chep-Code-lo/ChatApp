package com.example.chatapp.chat;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Chronometer;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;
import androidx.core.widget.NestedScrollView;
import com.example.chatapp.R;
import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;

/** Transient, plain-text sheet. Owning activity closes it onStop, including rotation. */
final class ChatAiSheet {
    private final ChatActivity host;
    private final Runnable onDismiss;
    private BottomSheetDialog dialog;
    private LinearLayout content;
    private TextView heading;
    private NestedScrollView scroll;
    private Chronometer elapsed;

    ChatAiSheet(ChatActivity host, Runnable onDismiss) {
        this.host = host;
        this.onDismiss = onDismiss;
    }

    private void inflate() {
        dialog = new BottomSheetDialog(host);
        dialog.setContentView(R.layout.chat_ai_sheet);
        dialog.setOnDismissListener(d -> {
            stopTimer();
            onDismiss.run();
        });
        dialog.setOnShowListener(d -> dialog.getBehavior().setState(BottomSheetBehavior.STATE_EXPANDED));
        heading = dialog.findViewById(R.id.aiTitle);
        content = dialog.findViewById(R.id.aiContent);
        scroll = dialog.findViewById(R.id.aiScroll);
        dialog.findViewById(R.id.aiClose).setOnClickListener(v -> dialog.dismiss());
    }

    void page(int title) {
        if (dialog == null) inflate();
        stopTimer();
        heading.setText(title);
        content.removeAllViews();
        scroll.scrollTo(0, 0);
        if (!dialog.isShowing()) dialog.show();
        else ChatMotion.reveal(content);
    }

    void close() { if (dialog != null) dialog.dismiss(); }

    void loading(int title) {
        page(title);
        host.getLayoutInflater().inflate(R.layout.chat_ai_loading, content, true);
        elapsed = content.findViewById(R.id.aiElapsed);
        elapsed.start();
    }

    private void stopTimer() {
        if (elapsed != null) {
            elapsed.stop();
            elapsed = null;
        }
    }

    TextView text(String value) {
        TextView view = new TextView(host);
        view.setTextAppearance(R.style.Text_Luma_Body);
        view.setTextColor(host.getColor(R.color.luma_text));
        view.setText(value);
        int gap = host.getResources().getDimensionPixelSize(R.dimen.luma_space_sm);
        view.setPaddingRelative(0, gap, 0, gap);
        content.addView(view);
        return view;
    }

    void label(int id) {
        TextView view = text(host.getString(id));
        view.setTextAppearance(R.style.Text_Luma_Label);
        view.setTextColor(host.getColor(R.color.luma_accent_text));
        view.setAccessibilityHeading(true);
    }

    MaterialButton action(int id, Runnable click) { return action(host.getString(id), click); }

    MaterialButton action(String name, Runnable click) {
        MaterialButton button = button(name);
        button.setOnClickListener(v -> click.run());
        return button;
    }

    MaterialButton button(String name) {
        MaterialButton button = (MaterialButton) host.getLayoutInflater().inflate(R.layout.chat_ai_action, content, false);
        button.setText(name);
        content.addView(button);
        return button;
    }

    MaterialSwitch toggle(int title, boolean selected) {
        MaterialSwitch view = new MaterialSwitch(host);
        view.setText(title);
        view.setMinHeight(host.getResources().getDimensionPixelSize(R.dimen.luma_touch_target));
        view.setChecked(selected);
        content.addView(view, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        return view;
    }

    EditText question(String initial) {
        View layout = host.getLayoutInflater().inflate(R.layout.chat_ai_edits, content, false);
        content.addView(layout);
        EditText field = layout.findViewById(R.id.aiQuestion);
        field.setText(initial);
        field.setSelection(field.length());
        return field;
    }

    void copy(String value) {
        action(R.string.ai_copy, () -> {
            ClipboardManager manager = host.getSystemService(ClipboardManager.class);
            if (manager != null) {
                ClipData clip = ClipData.newPlainText(heading.getText(), value);
                android.os.PersistableBundle extras = new android.os.PersistableBundle();
                extras.putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true);
                clip.getDescription().setExtras(extras);
                manager.setPrimaryClip(clip);
            } else {
                Toast.makeText(host, R.string.ai_failed, Toast.LENGTH_SHORT).show();
            }
        });
    }
}
