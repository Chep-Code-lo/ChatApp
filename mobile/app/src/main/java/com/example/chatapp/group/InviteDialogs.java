package com.example.chatapp.group;

import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.PersistableBundle;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import androidx.appcompat.app.AlertDialog;
import com.example.chatapp.R;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputLayout;
import java.util.function.Consumer;

final class InviteDialogs {
    private InviteDialogs() {}

    // Preview callers pass no submit callback and cannot issue requests.
    static AlertDialog input(Context context, boolean create, Consumer<String> submit) {
        if (!create) return join(context, submit);
        EditText input = new EditText(context);
        input.setSingleLine();
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setHint(R.string.group_invite_hours);
        input.setText(String.format(context.getResources().getConfiguration().getLocales().get(0), "%d", 24));
        input.selectAll();
        AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle(R.string.group_invite_create)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.group_invite_create, null)
                .create();
        int pad = Math.round(context.getResources().getDisplayMetrics().density * 24);
        dialog.setView(input, pad, pad / 2, pad, 0);
        dialog.setMessage(context.getString(R.string.group_invite_hours));
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(submit != null);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = input.getText().toString().strip();
            if (GroupInvite.hours(value) == 0) {
                input.setError(context.getString(R.string.group_invite_hours));
                return;
            }
            dialog.dismiss();
            if (submit != null) submit.accept(value);
        });
        return dialog;
    }

    private static AlertDialog join(Context context, Consumer<String> submit) {
        AlertDialog dialog = new MaterialAlertDialogBuilder(context)
                .setView(R.layout.group_dialog_join)
                .create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        TextInputLayout field = dialog.findViewById(R.id.groupInviteField);
        EditText input = dialog.findViewById(R.id.groupInviteCode);
        View confirm = dialog.findViewById(R.id.groupInviteConfirm);
        dialog.findViewById(R.id.groupInviteCancel).setOnClickListener(view -> dialog.cancel());
        confirm.setEnabled(submit != null);
        confirm.setOnClickListener(view -> {
            if (!dialog.isShowing() || submit == null) return;
            String token = input.getText().toString().strip();
            if (!GroupInvite.validToken(token)) {
                field.setError(context.getString(R.string.group_invite_invalid));
                input.requestFocus();
                return;
            }
            dialog.dismiss();
            submit.accept(token);
        });
        input.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                if (field.getError() != null) field.setError(null);
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });
        input.setOnEditorActionListener((view, action, event) ->
                action == EditorInfo.IME_ACTION_DONE && confirm.isEnabled() && confirm.performClick());
        return dialog;
    }

    static AlertDialog created(Context context, long id, String expiry, String token, Runnable consumed) {
        AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle(context.getString(R.string.group_invite_created, id))
                .setMessage(context.getString(R.string.group_invite_once, expiry, token))
                .setNegativeButton(android.R.string.cancel, (d, which) -> consumed.run())
                .setOnCancelListener(d -> consumed.run())
                .setPositiveButton(R.string.group_invite_copy, (d, which) -> {
                    ClipData clip = ClipData.newPlainText(context.getString(R.string.group_invites), token);
                    PersistableBundle extras = new PersistableBundle();
                    extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
                    clip.getDescription().setExtras(extras);
                    context.getSystemService(ClipboardManager.class).setPrimaryClip(clip);
                    consumed.run();
                }).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.setCanceledOnTouchOutside(false);
        dialog.show();
        return dialog;
    }
}
