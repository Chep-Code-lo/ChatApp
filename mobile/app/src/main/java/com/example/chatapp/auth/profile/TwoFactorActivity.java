package com.example.chatapp.auth.profile;

import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import androidx.lifecycle.ViewModelProvider;
import com.example.chatapp.R;
import com.example.chatapp.auth.AuthValidator;
import com.google.android.material.textfield.TextInputLayout;

public class TwoFactorActivity extends AccountScreen {
    private enum Action { NONE, LOAD, SETUP, ENABLE, DISABLE }

    private AccountWork work;
    private TextView statusBadge, description, secretText;
    private View retryButton, offGroup, setupGroup, onGroup;
    private TextView setupButton, enableButton, disableButton, copyButton, openAppButton;
    private TextInputLayout setupPasswordLayout, enableCodeLayout, disablePasswordLayout, disableCodeLayout;
    private EditText setupPassword, enableCode, disablePassword, disableCode;
    private boolean loaded;
    private boolean enabled;
    private Action activeAction = Action.NONE;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        work = new ViewModelProvider(this).get(AccountWork.class);
        if (!work.active()) { finish(); return; }
        setup(R.layout.auth_activity_two_factor, R.string.auth_totp_title);

        statusBadge = findViewById(R.id.authTotpStatusBadge);
        description = findViewById(R.id.authTotpDescription);
        secretText = findViewById(R.id.authTotpSecretText);
        retryButton = findViewById(R.id.authTotpRetry);
        offGroup = findViewById(R.id.authTotpOffGroup);
        setupGroup = findViewById(R.id.authTotpSetupGroup);
        onGroup = findViewById(R.id.authTotpOnGroup);

        setupPasswordLayout = findViewById(R.id.authTotpSetupPasswordLayout);
        setupPassword = findViewById(R.id.authTotpSetupPassword);
        setupButton = findViewById(R.id.authTotpSetupButton);

        copyButton = findViewById(R.id.authTotpCopyButton);
        openAppButton = findViewById(R.id.authTotpOpenAppButton);
        enableCodeLayout = findViewById(R.id.authTotpEnableCodeLayout);
        enableCode = findViewById(R.id.authTotpEnableCode);
        enableButton = findViewById(R.id.authTotpEnableButton);

        disablePasswordLayout = findViewById(R.id.authTotpDisablePasswordLayout);
        disablePassword = findViewById(R.id.authTotpDisablePassword);
        disableCodeLayout = findViewById(R.id.authTotpDisableCodeLayout);
        disableCode = findViewById(R.id.authTotpDisableCode);
        disableButton = findViewById(R.id.authTotpDisableButton);

        clearOnEdit(setupPassword, setupPasswordLayout);
        clearOnEdit(enableCode, enableCodeLayout);
        clearOnEdit(disablePassword, disablePasswordLayout);
        clearOnEdit(disableCode, disableCodeLayout);

        if (state != null) {
            loaded = state.getBoolean("loaded");
            enabled = state.getBoolean("enabled");
            String savedAction = state.getString("action");
            if (savedAction != null) activeAction = Action.valueOf(savedAction);
        }

        retryButton.setOnClickListener(v -> loadStatus());
        setupButton.setOnClickListener(v -> startSetup());
        copyButton.setOnClickListener(v -> copySecret());
        openAppButton.setOnClickListener(v -> openAuthenticatorApp());
        enableButton.setOnClickListener(v -> confirmEnable());
        disableButton.setOnClickListener(v -> confirmDisable());

        work.result.observe(this, result -> {
            if (result == null) return;
            if (!work.active()) { finish(); return; }
            work.consume();
            Action completed = activeAction;
            activeAction = Action.NONE;
            if (result.error != 0) {
                handleError(completed, result.error);
                render();
                return;
            }
            switch (completed) {
                case LOAD:
                    loaded = true;
                    enabled = result.data != null && result.data.optBoolean("enabled", false);
                    if (enabled) {
                        work.pendingTotpSecret = null;
                        work.pendingTotpUri = null;
                    }
                    break;
                case SETUP:
                    loaded = true;
                    enabled = false;
                    setupPassword.getText().clear();
                    work.pendingTotpSecret = result.data == null ? null : result.data.optString("secret", null);
                    work.pendingTotpUri = result.data == null ? null : result.data.optString("otpauthUri", null);
                    break;
                case ENABLE:
                    loaded = true;
                    enabled = true;
                    enableCode.getText().clear();
                    work.pendingTotpSecret = null;
                    work.pendingTotpUri = null;
                    Toast.makeText(this, R.string.auth_totp_enabled, Toast.LENGTH_LONG).show();
                    break;
                case DISABLE:
                    loaded = true;
                    enabled = false;
                    disablePassword.getText().clear();
                    disableCode.getText().clear();
                    Toast.makeText(this, R.string.auth_totp_disabled, Toast.LENGTH_LONG).show();
                    break;
                default:
                    break;
            }
            render();
        });

        if (!loaded && !work.busy()) loadStatus();
        render();
    }

    private void loadStatus() {
        if (work.busy() || !work.active()) return;
        activeAction = Action.LOAD;
        work.start(AccountApi::totpStatus);
        render();
    }

    private void startSetup() {
        if (work.busy() || !work.active()) return;
        if (!AuthValidator.hasPassword(setupPassword.getText())) {
            setupPasswordLayout.setError(getString(R.string.auth_password_required));
            setupPassword.requestFocus();
            return;
        }
        String current = setupPassword.getText().toString();
        activeAction = Action.SETUP;
        work.start(api -> api.setupTotp(current));
        render();
    }

    private void confirmEnable() {
        if (work.busy() || !work.active()) return;
        String code = enableCode.getText() == null ? "" : enableCode.getText().toString().strip();
        if (!code.matches("[0-9]{6}")) {
            enableCodeLayout.setError(getString(R.string.auth_totp_format_error));
            enableCode.requestFocus();
            return;
        }
        activeAction = Action.ENABLE;
        work.start(api -> {
            api.enableTotp(code);
            return null;
        });
        render();
    }

    private void confirmDisable() {
        if (work.busy() || !work.active()) return;
        boolean passOk = AuthValidator.hasPassword(disablePassword.getText());
        String code = disableCode.getText() == null ? "" : disableCode.getText().toString().strip();
        boolean codeOk = code.matches("[0-9]{6}");
        disablePasswordLayout.setError(passOk ? null : getString(R.string.auth_password_required));
        disableCodeLayout.setError(codeOk ? null : getString(R.string.auth_totp_format_error));
        if (!passOk || !codeOk) {
            (!passOk ? disablePassword : disableCode).requestFocus();
            return;
        }
        String current = disablePassword.getText().toString();
        activeAction = Action.DISABLE;
        work.start(api -> {
            api.disableTotp(current, code);
            return null;
        });
        render();
    }

    private void copySecret() {
        if (work.pendingTotpSecret == null) return;
        ClipboardManager clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) return;
        ClipData clip = ClipData.newPlainText(getString(R.string.auth_totp_secret_label), work.pendingTotpSecret);
        PersistableBundle extras = new PersistableBundle();
        extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
        clip.getDescription().setExtras(extras);
        clipboard.setPrimaryClip(clip);
        Toast.makeText(this, R.string.auth_totp_copied, Toast.LENGTH_SHORT).show();
    }

    private void openAuthenticatorApp() {
        if (work.pendingTotpUri == null) return;
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(work.pendingTotpUri)));
        } catch (ActivityNotFoundException missing) {
            Toast.makeText(this, R.string.auth_totp_no_app, Toast.LENGTH_LONG).show();
        }
    }

    private void handleError(Action action, int errorRes) {
        if (errorRes == R.string.auth_wrong_current) {
            if (action == Action.SETUP) {
                setupPasswordLayout.setError(getString(errorRes));
                setupPassword.requestFocus();
                return;
            }
            if (action == Action.DISABLE) {
                disablePasswordLayout.setError(getString(errorRes));
                disablePassword.requestFocus();
                return;
            }
        }
        if (errorRes == R.string.auth_totp_invalid) {
            if (action == Action.ENABLE) {
                enableCodeLayout.setError(getString(errorRes));
                enableCode.requestFocus();
                return;
            }
            if (action == Action.DISABLE) {
                disableCodeLayout.setError(getString(errorRes));
                disableCode.requestFocus();
                return;
            }
        }
        Toast.makeText(this, errorRes, Toast.LENGTH_LONG).show();
    }

    private void render() {
        boolean busy = work.busy();
        boolean hasSetup = work.pendingTotpSecret != null && !enabled;

        retryButton.setVisibility(!loaded && !busy ? View.VISIBLE : View.GONE);
        offGroup.setVisibility(loaded && !enabled && !hasSetup ? View.VISIBLE : View.GONE);
        setupGroup.setVisibility(loaded && hasSetup ? View.VISIBLE : View.GONE);
        onGroup.setVisibility(loaded && enabled ? View.VISIBLE : View.GONE);

        if (!loaded) {
            statusBadge.setText(R.string.auth_totp_status_loading);
            description.setText(R.string.auth_totp_intro);
        } else if (enabled) {
            statusBadge.setText(R.string.auth_totp_status_on);
            description.setText(R.string.auth_totp_on_desc);
        } else if (hasSetup) {
            statusBadge.setText(R.string.auth_totp_status_setup);
            description.setText(R.string.auth_totp_setup_hint);
            secretText.setText(formatSecret(work.pendingTotpSecret));
        } else {
            statusBadge.setText(R.string.auth_totp_status_off);
            description.setText(R.string.auth_totp_intro);
        }

        setupPassword.setEnabled(!busy);
        setupButton.setEnabled(!busy);
        setupButton.setText(busy && activeAction == Action.SETUP ? R.string.auth_account_wait : R.string.auth_totp_setup_button);

        copyButton.setEnabled(!busy);
        openAppButton.setEnabled(!busy);
        enableCode.setEnabled(!busy);
        enableButton.setEnabled(!busy);
        enableButton.setText(busy && activeAction == Action.ENABLE ? R.string.auth_account_wait : R.string.auth_totp_enable_button);

        disablePassword.setEnabled(!busy);
        disableCode.setEnabled(!busy);
        disableButton.setEnabled(!busy);
        disableButton.setText(busy && activeAction == Action.DISABLE ? R.string.auth_account_wait : R.string.auth_totp_disable_button);
    }

    private static String formatSecret(String secret) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < secret.length(); i++) {
            if (i > 0 && i % 4 == 0) out.append(' ');
            out.append(secret.charAt(i));
        }
        return out.toString();
    }

    private static void clearOnEdit(EditText field, TextInputLayout layout) {
        field.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { layout.setError(null); }
        });
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putBoolean("loaded", loaded);
        out.putBoolean("enabled", enabled);
        out.putString("action", activeAction.name());
        super.onSaveInstanceState(out);
    }
}
