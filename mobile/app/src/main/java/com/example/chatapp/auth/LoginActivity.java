package com.example.chatapp.auth;

import com.example.chatapp.auth.password.ForgotPasswordActivity;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.example.chatapp.R;
import com.example.chatapp.core.storage.AndroidSessions;
import com.example.chatapp.core.storage.AuthSessionManager;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

public class LoginActivity extends AppCompatActivity {
    private TextInputLayout phoneLayout;
    private TextInputLayout passwordLayout;
    private TextInputEditText phone;
    private TextInputEditText password;
    private MaterialButton login;
    private TextView status;
    private boolean submitting;
    private LoginApi.Cancel pending;
    private long generation;
    private long retryAt;
    private final Runnable countdown = this::updateCountdown;

    private static final ThreadPoolExecutor SESSION_IO = new ThreadPoolExecutor(
            1, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(4));
    private AuthSessionManager sessions;
    private long attempt;

    interface Services {
        LoginApi.Transport transport();
        void acceptSession(LoginActivity source, AuthSessionManager.Handle session);
    }

    static volatile Services services;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.enableEdgeToEdge(getWindow());
        setContentView(R.layout.auth_activity_login);
        sessions = AndroidSessions.get(this);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.screenRoot), (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });

        phoneLayout = findViewById(R.id.authPhoneLayout);
        passwordLayout = findViewById(R.id.authPasswordLayout);
        phone = findViewById(R.id.authPhone);
        password = findViewById(R.id.authPassword);
        login = findViewById(R.id.authLoginButton);
        status = findViewById(R.id.authLoginStatus);
        if (savedInstanceState != null) retryAt = savedInstanceState.getLong("auth.retryAt");
        setSubmitting(false);
        clearErrorOnEdit(phone, phoneLayout);
        clearErrorOnEdit(password, passwordLayout);
        login.setOnClickListener(view -> submit());
        findViewById(R.id.authForgotButton).setOnClickListener(view -> {
            try {
                startActivity(new Intent(this, ForgotPasswordActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
            } catch (ActivityNotFoundException missingRoute) {
                status.setText(R.string.auth_recovery_missing);
                status.setVisibility(View.VISIBLE);
            }
        });
        findViewById(R.id.authRegisterButton).setOnClickListener(view -> {
            try {
                startActivity(new Intent(this, RegisterActivity.class)
                        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP));
            } catch (ActivityNotFoundException missingRoute) {
                status.setText(R.string.auth_register_route_missing);
                status.setVisibility(View.VISIBLE);
            }
        });
        password.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            submit();
            return true;
        });
    }

    private void clearErrorOnEdit(TextInputEditText field, TextInputLayout layout) {
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable value) {
                layout.setError(null);
                if (retryAt == 0) status.setVisibility(View.GONE);
            }
        });
    }

    private void submit() {
        if (submitting || retryAt > SystemClock.elapsedRealtime()) return;
        status.setVisibility(View.GONE);
        String number = phone.getText() == null ? "" : phone.getText().toString();
        boolean phoneOk = AuthValidator.hasPhoneSyntax(number);
        boolean passwordOk = AuthValidator.hasPassword(password.getText());
        phoneLayout.setError(phoneOk ? null : getString(number.isBlank()
                ? R.string.auth_phone_required : R.string.auth_phone_invalid));
        passwordLayout.setError(passwordOk ? null : getString(R.string.auth_password_required));
        if (!phoneOk || !passwordOk) {
            (phoneOk ? password : phone).requestFocus();
            return;
        }

        Services current = services;
        if (current == null) {
            show(R.string.auth_login_unavailable);
            return;
        }
        setSubmitting(true);
        long request = ++generation;
        attempt = sessions.beginLogin();
        try {
            String body = LoginApi.request(number, password.getText().toString());
            pending = current.transport().postJson(LoginApi.URL, body, new LoginApi.Callback() {
                @Override public void response(int http, String json, String retryAfter) {
                    deliver(LoginApi.parse(http, json, retryAfter));
                }

                @Override public void failure(java.io.IOException cause) {
                    deliver(LoginApi.failure(cause));
                }

                private void deliver(LoginApi.Result result) {
                    login.post(() -> {
                        if (generation != request || isFinishing() || isDestroyed()) return;
                        pending = null;
                        if (services != current) {
                            setSubmitting(false);
                            generation++;
                            return;
                        }
                        long delivery = ++generation;
                        if (result.session != null) {
                            password.getText().clear();
                            saveSession(current, result.session, delivery, attempt);
                        } else {
                            setSubmitting(false);
                            renderError(result);
                        }
                    });
                }
            });
        } catch (org.json.JSONException | SecurityException failure) {
            generation++;
            setSubmitting(false);
            show(R.string.auth_login_unavailable);
        }
    }

    private void saveSession(Services owner, LoginApi.Session data, long delivery, long ticket) {
        try {
            SESSION_IO.execute(() -> {
                AuthSessionManager.Handle saved;
                try {
                    saved = sessions.login(ticket, data.accountId, data.accessToken, data.refreshToken);
                } catch (java.io.IOException | RuntimeException failure) {
                    saved = null;
                }
                AuthSessionManager.Handle handle = saved;
                runOnUiThread(() -> {
                    if (generation != delivery || isFinishing() || isDestroyed()) return;
                    setSubmitting(false);
                    if (services != owner) return;
                    if (handle == null || sessions.currentHandle() != handle) {
                        show(R.string.auth_session_unavailable);
                        return;
                    }
                    owner.acceptSession(this, handle);
                });
            });
        } catch (java.util.concurrent.RejectedExecutionException busy) {
            setSubmitting(false);
            show(R.string.auth_session_unavailable);
        }
    }

    private void show(int message) {
        status.setText(message);
        status.setVisibility(View.VISIBLE);
    }

    private void renderError(LoginApi.Result result) {
        switch (result.error) {
            case INVALID_CREDENTIALS: show(R.string.auth_invalid_credentials); break;
            case INCOMPLETE: show(R.string.auth_login_incomplete); break;
            case VALIDATION: show(R.string.auth_login_validation); break;
            case UNAVAILABLE: show(R.string.auth_login_service); break;
            case NETWORK: show(R.string.auth_login_network); break;
            case TIMEOUT: show(R.string.auth_login_timeout); break;
            case TLS: show(R.string.auth_login_tls); break;
            case MALFORMED: show(R.string.auth_login_malformed); break;
            case RATE_LIMITED:
                if (result.retrySeconds == 0) {
                    show(R.string.auth_login_limited);
                } else {
                    retryAt = SystemClock.elapsedRealtime() + result.retrySeconds * 1000L;
                    updateCountdown();
                }
                break;
            default: show(R.string.auth_login_http);
        }
    }

    private void updateCountdown() {
        login.removeCallbacks(countdown);
        long remaining = retryAt - SystemClock.elapsedRealtime();
        if (remaining <= 0) {
            retryAt = 0;
            login.setEnabled(!submitting);
            status.setVisibility(View.GONE);
            return;
        }
        login.setEnabled(false);
        status.setText(getString(R.string.auth_login_wait, (remaining + 999) / 1000));
        status.setVisibility(View.VISIBLE);
        login.postDelayed(countdown, Math.min(1000, remaining));
    }

    @Override protected void onStart() {
        super.onStart();
        if (retryAt != 0) updateCountdown();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        state.putLong("auth.retryAt", retryAt);
        super.onSaveInstanceState(state);
    }

    @Override protected void onStop() {
        generation++;
        if (attempt != 0) sessions.cancelLogin(attempt);
        login.removeCallbacks(countdown);
        if (pending != null) pending.cancel();
        pending = null;
        setSubmitting(false);
        super.onStop();
    }

    private void setSubmitting(boolean active) {
        submitting = active;
        login.setEnabled(!active && retryAt <= SystemClock.elapsedRealtime());
        findViewById(R.id.authForgotButton).setEnabled(!active);
        findViewById(R.id.authRegisterButton).setEnabled(!active);
        login.setText(active ? R.string.auth_login_loading : R.string.auth_login_submit);
        phone.setEnabled(!active);
        password.setEnabled(!active);
    }
}
