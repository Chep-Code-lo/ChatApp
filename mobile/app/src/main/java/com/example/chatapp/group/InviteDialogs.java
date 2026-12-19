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
import java.util.function.Consumer;

final class InviteDialogs {
    private InviteDialogs() {}

    // Preview callers pass no submit callback and cannot issue requests.
    static AlertDialog input(Context context, boolean create, Consumer<String> submit) {
        EditText input = new EditText(context);
        input.setSingleLine();
        input.setSaveEnabled(false);
        input.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setImeOptions(EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setInputType(create ? InputType.TYPE_CLASS_NUMBER
                : InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        input.setHint(create ? R.string.group_invite_hours : R.string.group_invite_input);
        if (create) {
            input.setText("24");
            input.selectAll();
        }
        AlertDialog dialog = new AlertDialog.Builder(context)
                .setTitle(create ? R.string.group_invite_create : R.string.group_invite_join_title)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(create ? R.string.group_invite_create : R.string.group_invite_join, null)
                .create();
        int pad = Math.round(context.getResources().getDisplayMetrics().density * 24);
        dialog.setView(input, pad, pad / 2, pad, 0);
        if (create) dialog.setMessage(context.getString(R.string.group_invite_hours));
        else dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setEnabled(submit != null);
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> {
            String value = input.getText().toString().strip();
            if (create ? GroupInvite.hours(value) == 0 : !GroupInvite.validToken(value)) {
                input.setError(context.getString(create ? R.string.group_invite_hours : R.string.group_invite_invalid));
                return;
            }
            dialog.dismiss();
            if (submit != null) submit.accept(value);
        });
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
