package com.example.chatapp.auth.password;

import com.example.chatapp.auth.AuthValidator;

import android.os.Bundle;
import android.widget.EditText;
import android.os.SystemClock;
import android.widget.Toast;
import androidx.lifecycle.ViewModelProvider;
import com.example.chatapp.auth.profile.AccountWork;
import com.example.chatapp.R;
import com.example.chatapp.core.utils.QuantityText;
import com.google.android.material.textfield.TextInputLayout;

public class ChangePasswordActivity extends RecoveryActivity {
    private TextInputLayout oldLayout, newLayout, repeatLayout;
    private EditText current, password, repeat;
    private AccountWork work;
    private long retryAt;
    private final Runnable countdown = this::render;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        work = new ViewModelProvider(this).get(AccountWork.class);
        if (!work.active()) { finish(); return; }
        setup(R.layout.auth_activity_change_password, R.string.auth_change_password);
        oldLayout = findViewById(R.id.authCurrentPasswordLayout);
        newLayout = findViewById(R.id.authNewPasswordLayout);
        repeatLayout = findViewById(R.id.authRepeatPasswordLayout);
        current = bind(oldLayout, false);
        password = bind(newLayout, false);
        repeat = bind(repeatLayout, true);
        if (state != null) retryAt = state.getLong("retryAt");
        work.result.observe(this, result -> {
            if (result == null) return;
            if (!work.active()) { finish(); return; }
            work.consume();
            retryAt = result.retryAt;
            render();
            if (result.error == 0) {
                current.getText().clear();
                password.getText().clear();
                repeat.getText().clear();
                Toast.makeText(this, R.string.auth_password_changed, Toast.LENGTH_LONG).show();
                finish();
            } else if (result.error == R.string.auth_wrong_current) {
                oldLayout.setError(getString(result.error));
                current.requestFocus();
            } else show(result.error);
        });
    }

    private void render() {
        submitButton.removeCallbacks(countdown);
        long left = retryAt - SystemClock.elapsedRealtime();
        oldLayout.setEnabled(!work.busy());
        newLayout.setEnabled(!work.busy());
        repeatLayout.setEnabled(!work.busy());
        submitButton.setEnabled(!work.busy() && left <= 0);
        if (left > 0) {
            submitButton.setText(QuantityText.format(getResources(), R.plurals.auth_request_wait, (left + 999) / 1000));
            submitButton.postDelayed(countdown, Math.min(1000, left));
        } else submitButton.setText(work.busy() ? R.string.auth_account_wait : R.string.auth_change_password);
    }

    @Override protected void onStart() {
        super.onStart();
        if (submitButton != null) render();
    }

    @Override protected void onStop() {
        if (submitButton != null) submitButton.removeCallbacks(countdown);
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putLong("retryAt", retryAt);
        super.onSaveInstanceState(state);
    }

    @Override void onEdit(TextInputLayout field) {
        if (field == newLayout) repeatLayout.setError(null);
    }

    @Override void submit() {
        if (work.busy() || retryAt > SystemClock.elapsedRealtime()) return;
        if (!work.active()) { finish(); return; }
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
        String oldValue = current.getText().toString();
        String newValue = password.getText().toString();
        status.setVisibility(android.view.View.GONE);
        work.start(api -> {
            api.password(oldValue, newValue);
            return null;
        });
        render();
    }
}
