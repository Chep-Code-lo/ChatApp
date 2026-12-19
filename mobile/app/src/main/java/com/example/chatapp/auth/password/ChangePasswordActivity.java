package com.example.chatapp.auth.password;

import com.example.chatapp.auth.AuthValidator;

import android.os.Bundle;
import android.widget.EditText;
import com.example.chatapp.R;
import com.google.android.material.textfield.TextInputLayout;

public class ChangePasswordActivity extends RecoveryActivity {
    private TextInputLayout oldLayout, newLayout, repeatLayout;
    private EditText current, password, repeat;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setup(R.layout.auth_activity_change_password, R.string.auth_change_password);
        oldLayout = findViewById(R.id.authCurrentPasswordLayout);
        newLayout = findViewById(R.id.authNewPasswordLayout);
        repeatLayout = findViewById(R.id.authRepeatPasswordLayout);
        current = bind(oldLayout, false);
        password = bind(newLayout, false);
        repeat = bind(repeatLayout, true);
    }

    @Override void onEdit(TextInputLayout field) {
        if (field == newLayout) repeatLayout.setError(null);
    }

    @Override void submit() {
        boolean known = AuthValidator.hasPassword(current.getText());
        boolean valid = AuthValidator.validPassword(password.getText());
        boolean same = AuthValidator.matches(password.getText(), repeat.getText());
        oldLayout.setError(known ? null : getString(R.string.auth_password_required));
        newLayout.setError(valid ? null : getString(R.string.auth_password_hint));
        repeatLayout.setError(same ? null : getString(R.string.auth_confirm_error));
        if (!known || !valid || !same) {
            (!known ? current : !valid ? password : repeat).requestFocus();
            return;
        }
        show(R.string.auth_change_offline);
    }
}
