package com.example.chatapp.auth.password;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.example.chatapp.R;
import com.google.android.material.textfield.TextInputLayout;

public class OtpActivity extends AppCompatActivity {
    private static final String ID = "auth.challengeId";
    private static final String PURPOSE = "auth.purpose";
    private static final String EXPIRY = "auth.expiresAt";
    private static final String RESEND = "auth.resendAt";
    private OtpChallenge challenge;
    private EditText code;
    private TextInputLayout layout;
    private TextView status, resend;
    private View verify;
    private final Runnable tick = this::renderTime;

    static Intent intent(Context context, OtpChallenge challenge) {
        return new Intent(context, OtpActivity.class)
                .putExtra(ID, challenge.id).putExtra(PURPOSE, challenge.purpose.name())
                .putExtra(EXPIRY, challenge.expiresAt).putExtra(RESEND, challenge.resendAt);
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        WindowCompat.enableEdgeToEdge(getWindow());
        setContentView(R.layout.auth_activity_otp);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.screenRoot), (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        findViewById(R.id.backButton).setOnClickListener(v -> finish());
        ((TextView) findViewById(R.id.toolbarTitle)).setText(R.string.auth_otp_toolbar);
        code = findViewById(R.id.authOtpCode);
        layout = findViewById(R.id.authOtpLayout);
        status = findViewById(R.id.authOtpStatus);
        verify = findViewById(R.id.authOtpVerify);
        resend = findViewById(R.id.authOtpResend);
        Intent source = getIntent();
        try {
            challenge = new OtpChallenge(source.getStringExtra(ID), source.getStringExtra(PURPOSE),
                    source.getLongExtra(EXPIRY, -1), source.getLongExtra(RESEND, -1));
        } catch (IllegalArgumentException invalid) {
            disable(R.string.auth_otp_missing);
            return;
        }
        boolean register = challenge.purpose == OtpChallenge.Purpose.REGISTER;
        ((TextView) findViewById(R.id.authOtpTitle)).setText(register
                ? R.string.auth_otp_register : R.string.auth_otp_reset);
        ((TextView) findViewById(R.id.authOtpHint)).setText(register
                ? R.string.auth_otp_register_hint : R.string.auth_otp_reset_hint);
        code.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable value) {
                layout.setError(null);
                if (code.isEnabled()) status.setVisibility(View.GONE);
            }
        });
        verify.setOnClickListener(v -> verifyCode());
        code.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            verifyCode();
            return true;
        });
        resend.setOnClickListener(v -> {
            renderTime();
            if (resend.isEnabled()) show(R.string.auth_otp_offline);
        });
    }

    @Override protected void onStart() {
        super.onStart();
        if (challenge != null) renderTime();
    }

    @Override protected void onStop() {
        resend.removeCallbacks(tick);
        super.onStop();
    }

    private void renderTime() {
        resend.removeCallbacks(tick);
        long now = System.currentTimeMillis();
        if (challenge.expired(now)) {
            disable(R.string.auth_otp_expired);
            return;
        }
        long seconds = challenge.secondsLeft(now);
        resend.setEnabled(seconds == 0);
        resend.setText(seconds == 0 ? getString(R.string.auth_otp_resend)
                : getString(R.string.auth_otp_wait, seconds));
        long delay = challenge.expiresAt - now;
        if (seconds > 0) delay = Math.min(delay, (challenge.resendAt - now - 1) % 1000 + 1);
        resend.postDelayed(tick, delay);
    }

    private void verifyCode() {
        renderTime();
        if (!verify.isEnabled()) return;
        status.setVisibility(View.GONE);
        if (!OtpChallenge.validCode(code.getText())) {
            layout.setError(getString(R.string.auth_otp_invalid));
            code.requestFocus();
            return;
        }
        show(R.string.auth_otp_offline);
    }

    private void disable(int message) {
        verify.setEnabled(false);
        resend.setEnabled(false);
        resend.setText(R.string.auth_otp_resend);
        code.setEnabled(false);
        code.getText().clear();
        layout.setError(null);
        show(message);
    }

    // Called only after the server verifies a RESET_PASSWORD challenge.
    void onResetVerified(String resetToken) {
        if (challenge == null || challenge.purpose != OtpChallenge.Purpose.RESET_PASSWORD
                || isFinishing() || isDestroyed()) return;
        try {
            ResetPasswordActivity.open(this, challenge, resetToken);
        } catch (IllegalArgumentException invalid) {
            disable(R.string.auth_reset_expired);
        } catch (android.content.ActivityNotFoundException missing) {
            disable(R.string.auth_recovery_missing);
        }
    }

    private void show(int message) {
        status.setText(message);
        status.setVisibility(View.VISIBLE);
    }
}
