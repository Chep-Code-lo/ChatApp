package com.example.chatapp.group;

import android.content.Context;
import android.text.InputType;
import android.widget.EditText;
import androidx.appcompat.app.AlertDialog;
import com.example.chatapp.R;
import java.util.function.Consumer;

final class GroupNameEditor {
    private GroupNameEditor() {}

    static boolean valid(String name) {
        return !name.isBlank() && name.codePointCount(0, name.length()) <= 100;
    }

    static AlertDialog show(Context context, String current, String draft, Consumer<String> save) {
        EditText input = new EditText(context);
        input.setSingleLine(true);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setHint(R.string.group_ui_name_hint);
        input.setText(draft == null ? current : draft);
        input.selectAll();
        int inset = Math.round(24 * context.getResources().getDisplayMetrics().density);
        AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle(R.string.group_rename)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.group_edit_save, null).create();
        dialog.setView(input, inset, inset / 2, inset, 0);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String name = input.getText().toString().strip();
            if (!valid(name)) {
                input.setError(context.getString(R.string.group_ui_invalid_name));
                return;
            }
            dialog.dismiss();
            if (!name.equals(current)) save.accept(name);
        });
        return dialog;
    }
}
