package com.example.chatapp.auth;

import com.example.chatapp.auth.password.ForgotPasswordActivity;

import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.example.chatapp.R;
import com.example.chatapp.chat.ChatActivity;
import com.example.chatapp.auth.profile.AccountApi;
import com.example.chatapp.auth.profile.SettingsActivity;
import com.example.chatapp.core.navigation.NavigationHelper;
import com.example.chatapp.core.storage.SessionManager;
import com.example.chatapp.core.storage.SessionRestore.State;
import com.example.chatapp.core.storage.AndroidSessions;
import com.example.chatapp.core.storage.AuthSessionManager;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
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
    private AlertDialog totpDialog;

    interface Services {
        LoginApi.Transport transport();
        void acceptSession(LoginActivity source, AuthSessionManager.Handle session);
    }

    static final class AppServices implements Services {
        private final LoginApi.Transport http = new LoginApi.HttpTransport(
                com.example.chatapp.core.network.ApiClient.HTTP.newBuilder());
        private AuthSessionManager.Handle owner;
        private SessionManager.Session chatSession;
        private Context application;
        private AccountApi initialSettings;
        private final android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());

        @Override public LoginApi.Transport transport() { return http; }

        @Override public void acceptSession(LoginActivity source, AuthSessionManager.Handle handle) {
            bind(source, handle);
        }

        void bind(Context source, AuthSessionManager.Handle handle) {
            AuthSessionManager sessions = AndroidSessions.get(source);
            if (handle == null || sessions.currentHandle() != handle || handle.get() == null) return;
            chatSession = NavigationHelper.onAuthenticated(source, handle.accountId, handle);
            owner = handle;
            application = source.getApplicationContext();
            cancelInitialSettings();
            AccountApi request = new AccountApi(sessions, handle);
            initialSettings = request;
            java.util.concurrent.CompletableFuture.runAsync(() -> {
                try {
                    org.json.JSONObject settings = request.settings();
                    main.post(() -> {
                        if (owner == handle && handle.get() != null && initialSettings == request) {
                            initialSettings = null;
                            SettingsActivity.apply(settings);
                        }
                    });
                } catch (Exception unavailable) {
                    // Profile can reload preferences without blocking access to Chat.
                }
            });
            ChatActivity.setRefreshRequester(requester -> {
                if (requester != chatSession || owner != handle) return;
                String previous = handle.get();
                AuthSessionManager manager = AndroidSessions.get(application);
                try {
                    SESSION_IO.execute(() -> SessionRenewal.refresh(manager, handle, previous));
                } catch (java.util.concurrent.RejectedExecutionException ignored) {
                    // An in-flight login or refresh already owns the queue.
                }
            });
        }

        void cancelInitialSettings() {
            if (initialSettings != null) initialSettings.cancel();
            initialSettings = null;
        }

        void tokenChanged(AuthSessionManager.Handle handle) {
            main.post(() -> {
                SessionManager.Session bound = sessionFor(handle);
                if (bound != null && handle.get() != null) ChatActivity.onAccessTokenRefreshed(bound);
            });
        }

        void invalidated(AuthSessionManager.Handle handle) {
            main.post(() -> {
                SessionManager.Session bound = sessionFor(handle);
                if (bound == null) return;
                owner = null;
                chatSession = null;
                cancelInitialSettings();
                ChatActivity.setRefreshRequester(null);
                NavigationHelper.onSignedOut(application, bound);
                Toast.makeText(application, R.string.auth_signin_again, Toast.LENGTH_LONG).show();
            });
        }

        SessionManager.Session sessionFor(AuthSessionManager.Handle handle) {
            return handle != null && handle == owner ? chatSession : null;
        }

        // Called on the main thread. Never wait for the server to leave the signed-in task.
        boolean signOut(Context app, AuthSessionManager.Handle expected) {
            SessionManager.Session bound = sessionFor(expected);
            AuthSessionManager sessions = AndroidSessions.get(app);
            if (bound == null || sessions.currentHandle() != expected) return false;
            try {
                SESSION_IO.execute(() -> {
                    String refresh;
                    synchronized (expected) {
                        refresh = sessions.refreshToken(expected);
                        if (refresh == null) return;
                        try {
                            sessions.clear(expected);
                        } catch (java.io.IOException | RuntimeException failure) {
                            warn(app, sessions, R.string.auth_logout_storage);
                        }
                    }
                    LoginApi.revoke(http, refresh, () -> warn(app, sessions, R.string.auth_logout_offline));
                });
            } catch (java.util.concurrent.RejectedExecutionException busy) {
                return false;
            }
            owner = null;
            chatSession = null;
            cancelInitialSettings();
            ChatActivity.setRefreshRequester(null);
            NavigationHelper.onSignedOut(app, bound);
            return true;
        }

        // Server already revoked all sessions when the account was disabled. Clear local state only.
        boolean clearDeletedSession(Context app, AuthSessionManager.Handle expected) {
            SessionManager.Session bound = sessionFor(expected);
            AuthSessionManager sessions = AndroidSessions.get(app);
            if (bound == null || sessions.currentHandle() != expected) return false;
            try {
                SESSION_IO.execute(() -> {
                    synchronized (expected) {
                        try {
                            sessions.clear(expected);
                        } catch (java.io.IOException | RuntimeException failure) {
                            warn(app, sessions, R.string.auth_logout_storage);
                        }
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException busy) {
                return false;
            }
            owner = null;
            chatSession = null;
            cancelInitialSettings();
            ChatActivity.setRefreshRequester(null);
            NavigationHelper.onSignedOut(app, bound);
            return true;
        }

        private void warn(Context app, AuthSessionManager sessions, int message) {
            app.getMainExecutor().execute(() -> {
                if (owner == null && sessions.currentHandle() == null)
                    Toast.makeText(app, message, Toast.LENGTH_LONG).show();
            });
        }
    }

    static final AppServices appServices = new AppServices();
    static volatile Services services = appServices;

    public static void acceptVerifiedSession(Context source, AuthSessionManager.Handle handle) {
        appServices.bind(source, handle);
    }

    public static final class Restore extends androidx.lifecycle.ViewModel {
        private final androidx.lifecycle.MutableLiveData<State> state = new androidx.lifecycle.MutableLiveData<>();
        private volatile AuthSessionManager.Handle verified;
        private volatile boolean closed;
        private volatile AccountApi pending;

        public Restore() {}

        public androidx.lifecycle.LiveData<State> state() { return state; }
        public AuthSessionManager.Handle verified() {
            return verified != null && verified.get() != null ? verified : null;
        }

        public void check(AuthSessionManager manager) {
            if (closed || state.getValue() != null && state.getValue() != State.UNAVAILABLE) return;
            state.setValue(State.CHECKING);
            try {
                SESSION_IO.execute(() -> {
                    State outcome = State.UNAVAILABLE;
                    try {
                        AuthSessionManager.Handle candidate = manager.restore();
                        if (candidate == null) outcome = State.LOGIN;
                        else {
                            pending = new AccountApi(manager, candidate);
                            if (closed) return;
                            boolean valid = pending.verify();
                            if (candidate == manager.currentHandle() && valid) {
                                verified = candidate;
                                outcome = State.VERIFIED;
                            } else if (manager.currentHandle() == null || candidate == manager.currentHandle()) {
                                outcome = State.LOGIN;
                            }
                        }
                    } catch (Exception unavailable) {
                        // An offline candidate is never handed to Chat.
                    } finally {
                        pending = null;
                        if (!closed) state.postValue(outcome);
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException busy) {
                state.setValue(State.UNAVAILABLE);
            }
        }
        @Override protected void onCleared() {
            closed = true;
            AccountApi request = pending;
            if (request != null) request.cancel();
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.enableEdgeToEdge(getWindow());
        setContentView(R.layout.auth_activity_login);
        findViewById(R.id.backButton).setOnClickListener(view -> finish());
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
        submit(null);
    }

    private void submit(String totpCode) {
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
            String body = LoginApi.request(number, password.getText().toString(), totpCode);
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
            case TWO_FACTOR_REQUIRED: promptTotpCode(null); break;
            case INVALID_TOTP_CODE: promptTotpCode(getString(R.string.auth_totp_invalid)); break;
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
        if (login == null) {
            super.onStop();
            return;
        }
        generation++;
        if (attempt != 0) sessions.cancelLogin(attempt);
        login.removeCallbacks(countdown);
        if (pending != null) pending.cancel();
        pending = null;
        setSubmitting(false);
        super.onStop();
    }

    private void promptTotpCode(String initialError) {
        if (isFinishing() || isDestroyed()) return;
        View content = getLayoutInflater().inflate(R.layout.auth_dialog_totp_code, null);
        TextInputLayout codeLayout = content.findViewById(R.id.authTotpCodeLayout);
        EditText codeInput = content.findViewById(R.id.authTotpCode);
        if (initialError != null) codeLayout.setError(initialError);
        codeInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { codeLayout.setError(null); }
        });
        if (totpDialog != null) totpDialog.dismiss();
        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.auth_totp_title)
                .setMessage(R.string.auth_totp_login_prompt)
                .setView(content)
                .setNegativeButton(R.string.common_cancel, null)
                .setPositiveButton(R.string.auth_totp_verify, null)
                .create();
        dialog.setOnShowListener(shown -> dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String code = codeInput.getText() == null ? "" : codeInput.getText().toString().strip();
            if (!code.matches("[0-9]{6}")) {
                codeLayout.setError(getString(R.string.auth_totp_format_error));
                codeInput.requestFocus();
                return;
            }
            codeInput.getText().clear();
            dialog.dismiss();
            submit(code);
        }));
        dialog.setOnDismissListener(d -> {
            if (totpDialog == dialog) totpDialog = null;
        });
        totpDialog = dialog;
        dialog.show();
    }

    @Override protected void onDestroy() {
        if (totpDialog != null) {
            totpDialog.dismiss();
            totpDialog = null;
        }
        super.onDestroy();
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
