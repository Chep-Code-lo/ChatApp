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
import androidx.lifecycle.ViewModelProvider;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.example.chatapp.R;
import com.example.chatapp.core.utils.QuantityText;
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
    private RegistrationFlow flow;
    private long verifyAt;
    private boolean locked;
    private int resendError;
    private final Runnable tick = this::renderTime;

    public static boolean canResume(Intent intent) {
        return intent != null && OtpChallenge.Purpose.REGISTER.name().equals(intent.getStringExtra(PURPOSE))
                && intent.getLongExtra(EXPIRY, 0) > System.currentTimeMillis();
    }

    public static Intent intent(Context context, OtpChallenge challenge) {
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
        Bundle source = state != null && state.containsKey(ID) ? state : getIntent().getExtras();
        if (source == null) {
            disable(R.string.auth_otp_missing);
            return;
        }
        try {
            challenge = new OtpChallenge(source.getString(ID), source.getString(PURPOSE),
                    source.getLong(EXPIRY, -1), source.getLong(RESEND, -1));
            verifyAt = source.getLong("otp.verifyAt");
            locked = source.getBoolean("otp.locked");
            resendError = source.getInt("otp.resendError");
        } catch (IllegalArgumentException invalid) {
            disable(R.string.auth_otp_missing);
            return;
        }
        boolean register = challenge.purpose == OtpChallenge.Purpose.REGISTER;
        if (register) setResult(RESULT_CANCELED, intent(this, challenge));
        ((TextView) findViewById(R.id.authOtpTitle)).setText(register
                ? R.string.auth_otp_register : R.string.auth_otp_reset);
        ((TextView) findViewById(R.id.authOtpHint)).setText(register
                ? R.string.auth_otp_register_hint : R.string.auth_otp_reset_hint);
        code.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable value) {
                layout.setError(null);
                if (code.isEnabled() && verifyAt == 0) status.setVisibility(View.GONE);
            }
        });
        verify.setOnClickListener(v -> verifyCode());
        code.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            verifyCode();
            return true;
        });
        flow = new ViewModelProvider(this).get(RegistrationFlow.class);
        flow.result().observe(this, this::onReply);
        resend.setOnClickListener(v -> {
            renderTime();
            if (!resend.isEnabled()) return;
            resendError = 0;
            flow.otp(challenge, null);
            show(R.string.auth_otp_sending);
            renderTime();
        });
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        if (challenge != null) {
            state.putString(ID, challenge.id);
            state.putString(PURPOSE, challenge.purpose.name());
            state.putLong(EXPIRY, challenge.expiresAt);
            state.putLong(RESEND, challenge.resendAt);
            state.putLong("otp.verifyAt", verifyAt);
            state.putBoolean("otp.locked", locked);
            state.putInt("otp.resendError", resendError);
        }
        super.onSaveInstanceState(state);
    }

    private void onReply(RegistrationFlow.Reply reply) {
        if (reply == null || isFinishing()) return;
        flow.consume();
        long now = System.currentTimeMillis();
        resendError = reply.action == RegistrationFlow.Action.RESEND ? reply.message : 0;
        if (reply.message != 0) {
            if (reply.message == R.string.auth_otp_locked) locked = true;
            if (reply.message == R.string.auth_otp_expired)
                challenge = new OtpChallenge(challenge.id, challenge.purpose.name(), now, challenge.resendAt);
            if (reply.retryAt > now) {
                if (reply.action == RegistrationFlow.Action.RESEND)
                    challenge = new OtpChallenge(challenge.id, challenge.purpose.name(),
                            challenge.expiresAt, Math.max(reply.retryAt, challenge.resendAt));
                else verifyAt = reply.retryAt;
            }
            show(reply.message);
            renderTime();
            return;
        }
        code.getText().clear();
        if (reply.action == RegistrationFlow.Action.RESEND) {
            challenge = reply.challenge;
            if (challenge.purpose == OtpChallenge.Purpose.REGISTER) setResult(RESULT_CANCELED, intent(this, challenge));
            verifyAt = 0;
            show(R.string.auth_otp_sent);
            renderTime();
        } else if (challenge.purpose == OtpChallenge.Purpose.REGISTER) {
            setResult(RESULT_OK);
            finish();
        } else {
            onResetVerified(reply.resetToken);
        }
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
        if (locked) {
            disable(R.string.auth_otp_locked);
            return;
        }
        boolean busy = flow.busy();
        boolean expired = challenge.expired(now);
        code.setEnabled(!busy && !expired);
        verify.setEnabled(!busy && !expired && now >= verifyAt);
        long seconds = challenge.secondsLeft(now);
        resend.setEnabled(!busy && seconds == 0);
        resend.setText(seconds == 0 ? getString(R.string.auth_otp_resend)
                : QuantityText.format(getResources(), R.plurals.auth_otp_wait, seconds));
        if (busy) return;
        if (resendError != 0) {
            show(resendError);
        } else if (expired) {
            show(R.string.auth_otp_expired);
        } else if (verifyAt > now) {
            status.setText(QuantityText.format(getResources(), R.plurals.auth_request_wait, (verifyAt - now + 999) / 1000));
            status.setVisibility(View.VISIBLE);
        } else if (verifyAt != 0) {
            verifyAt = 0;
            status.setVisibility(View.GONE);
        }
        if (expired && seconds == 0) return;
        long delay = expired ? 1000 : challenge.expiresAt - now;
        if (verifyAt > now) delay = Math.min(delay, Math.min(1000, verifyAt - now));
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
        flow.otp(challenge, code.getText().toString());
        show(R.string.auth_otp_checking);
        renderTime();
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
