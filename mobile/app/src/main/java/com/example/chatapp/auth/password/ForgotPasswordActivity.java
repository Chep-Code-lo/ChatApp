package com.example.chatapp.auth.password;

import com.example.chatapp.auth.AuthValidator;

import androidx.lifecycle.ViewModelProvider;
import android.os.Bundle;
import android.os.SystemClock;
import android.widget.EditText;

import com.example.chatapp.R;
import com.example.chatapp.core.utils.QuantityText;
import com.google.android.material.textfield.TextInputLayout;

public class ForgotPasswordActivity extends RecoveryActivity {
    private TextInputLayout phoneLayout;
    private EditText phone;
    private RegistrationFlow flow;
    private long retryAt;
    private final Runnable countdown = this::render;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setup(R.layout.auth_activity_forgot_password, R.string.auth_forgot_title);
        phoneLayout = findViewById(R.id.authRecoveryPhoneLayout);
        phone = bind(phoneLayout, true);
        if (state != null) retryAt = state.getLong("retryAt");
        flow = new ViewModelProvider(this).get(RegistrationFlow.class);
        flow.result().observe(this, result -> {
            if (result == null || isFinishing()) return;
            flow.consume();
            long wait = result.retryAt - System.currentTimeMillis();
            retryAt = wait > 0 ? SystemClock.elapsedRealtime() + wait : 0;
            render();
            if (result.challenge != null) startActivity(OtpActivity.intent(this, result.challenge));
            else show(result.message);
        });
    }

    @Override void submit() {
        if (flow.busy() || retryAt > SystemClock.elapsedRealtime()) return;
        String number = phone.getText().toString();
        if (!AuthValidator.hasPhoneSyntax(number)) {
            phoneLayout.setError(getString(number.isBlank()
                    ? R.string.auth_phone_required : R.string.auth_phone_invalid));
            phone.requestFocus();
            return;
        }
        status.setVisibility(android.view.View.GONE);
        flow.forgot(number);
        render();
    }

    private void render() {
        submitButton.removeCallbacks(countdown);
        long left = retryAt - SystemClock.elapsedRealtime();
        phoneLayout.setEnabled(!flow.busy());
        submitButton.setEnabled(!flow.busy() && left <= 0);
        if (left > 0) {
            submitButton.setText(QuantityText.format(getResources(), R.plurals.auth_request_wait, (left + 999) / 1000));
            submitButton.postDelayed(countdown, Math.min(1000, left));
        } else submitButton.setText(flow.busy() ? R.string.auth_account_wait : R.string.auth_forgot_submit);
    }

    @Override protected void onStart() {
        super.onStart();
        render();
    }

    @Override protected void onStop() {
        submitButton.removeCallbacks(countdown);
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putLong("retryAt", retryAt);
        super.onSaveInstanceState(state);
    }
}
