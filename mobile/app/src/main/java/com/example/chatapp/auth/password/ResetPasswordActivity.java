package com.example.chatapp.auth.password;

import com.example.chatapp.auth.AuthValidator;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.widget.EditText;

import com.example.chatapp.R;
import com.google.android.material.textfield.TextInputLayout;

public class ResetPasswordActivity extends RecoveryActivity {
    private static final String ID = "auth.reset.challenge";
    private static final ResetGrant GRANT = new ResetGrant();
    private String id;
    private TextInputLayout first, second;
    private EditText password, confirmation;
    private final Runnable expiry = this::checkExpiry;

    static void open(OtpActivity source, OtpChallenge challenge, String resetToken) {
        GRANT.issue(challenge, resetToken, SystemClock.elapsedRealtime());
        String issuedId = challenge.id;
        new android.os.Handler(android.os.Looper.getMainLooper()).postDelayed(
                () -> GRANT.discard(issuedId), ResetGrant.TTL);
        try {
            source.startActivity(new Intent(source, ResetPasswordActivity.class)
                    .putExtra(ID, challenge.id));
            source.finish();
        } catch (ActivityNotFoundException missing) {
            GRANT.discard(challenge.id);
            throw missing;
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setup(R.layout.auth_activity_reset_password, R.string.auth_reset_title);
        id = getIntent().getStringExtra(ID);
        first = findViewById(R.id.authNewPasswordLayout);
        second = findViewById(R.id.authRepeatPasswordLayout);
        password = bind(first, false);
        confirmation = bind(second, true);
    }

    @Override void onEdit(TextInputLayout field) {
        if (field == first) second.setError(null);
    }

    @Override protected void onStart() {
        super.onStart();
        checkExpiry();
    }

    private void checkExpiry() {
        submitButton.removeCallbacks(expiry);
        long left = GRANT.remaining(id, SystemClock.elapsedRealtime());
        if (left > 0) {
            submitButton.postDelayed(expiry, left);
            return;
        }
        password.getText().clear();
        confirmation.getText().clear();
        first.setEnabled(false);
        second.setEnabled(false);
        show(R.string.auth_reset_expired);
        submitButton.setText(R.string.auth_reset_restart);
        submitButton.setOnClickListener(v -> finish());
    }

    @Override protected void onStop() {
        submitButton.removeCallbacks(expiry);
        super.onStop();
    }

    @Override protected void onDestroy() {
        if (!isChangingConfigurations()) GRANT.discard(id);
        super.onDestroy();
    }

    @Override void submit() {
        if (GRANT.remaining(id, SystemClock.elapsedRealtime()) == 0) {
            checkExpiry();
            return;
        }
        boolean valid = AuthValidator.validPassword(password.getText());
        boolean match = AuthValidator.matches(password.getText(), confirmation.getText());
        first.setError(valid ? null : getString(R.string.auth_password_hint));
        second.setError(match ? null : getString(R.string.auth_confirm_error));
        if (!valid || !match) {
            (valid ? confirmation : password).requestFocus();
            return;
        }
        show(R.string.auth_reset_offline);
    }
}
