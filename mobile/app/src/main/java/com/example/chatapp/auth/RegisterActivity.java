package com.example.chatapp.auth;

import android.os.Bundle;
import android.os.SystemClock;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;
import android.widget.TextView;
import android.widget.Toast;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.lifecycle.ViewModelProvider;
import com.example.chatapp.auth.password.OtpActivity;
import com.example.chatapp.auth.password.RegistrationFlow;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.example.chatapp.R;
import com.example.chatapp.core.utils.QuantityText;
import com.google.android.material.textfield.TextInputLayout;

public class RegisterActivity extends AppCompatActivity {
    private TextInputLayout name, phone, email, password, confirmation;
    private TextView status, submitButton;
    private RegistrationFlow flow;
    private long retryAt;
    private final Runnable countdown = this::render;
    private final ActivityResultLauncher<android.content.Intent> otp = registerForActivityResult(
            new ActivityResultContracts.StartActivityForResult(), result -> {
                if (result.getResultCode() == RESULT_OK) {
                    Toast.makeText(this, R.string.auth_register_done, Toast.LENGTH_LONG).show();
                    setResult(RESULT_OK);
                    finish();
                } else if (result.getData() != null) {
                    resumeVerification(result.getData());
                }
            });

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.enableEdgeToEdge(getWindow());
        setContentView(R.layout.auth_activity_register);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.screenRoot), (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        ((TextView) findViewById(R.id.toolbarTitle)).setText(R.string.auth_register_title);
        findViewById(R.id.backButton).setOnClickListener(v -> finish());
        status = findViewById(R.id.authRegisterStatus);
        name = findViewById(R.id.authNameLayout);
        name.setLengthCounter(value -> Character.codePointCount(value, 0, value.length()));
        name.setCounterMaxLength(100);
        name.setCounterEnabled(true);
        phone = findViewById(R.id.authPhoneLayout);
        email = findViewById(R.id.authEmailLayout);
        password = findViewById(R.id.authPasswordLayout);
        confirmation = findViewById(R.id.authConfirmPasswordLayout);
        for (TextInputLayout field : new TextInputLayout[]{name, phone, email, password, confirmation}) {
            watch(field);
        }
        submitButton = findViewById(R.id.authRegisterSubmit);
        submitButton.setOnClickListener(v -> submit());
        if (savedInstanceState != null) retryAt = savedInstanceState.getLong("register.retry");
        flow = new ViewModelProvider(this).get(RegistrationFlow.class);
        flow.result().observe(this, reply -> {
            if (reply == null || isFinishing()) return;
            flow.consume();
            long wait = reply.retryAt - System.currentTimeMillis();
            retryAt = wait > 0 ? SystemClock.elapsedRealtime() + wait : 0;
            render();
            if (reply.challenge != null) {
                input(password).getText().clear();
                input(confirmation).getText().clear();
                otp.launch(OtpActivity.intent(this, reply.challenge));
            } else if (retryAt <= SystemClock.elapsedRealtime()) {
                status.setText(reply.message);
                status.setVisibility(View.VISIBLE);
            }
        });
        input(confirmation).setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            submit();
            return true;
        });
    }

    private android.content.Intent pendingVerification;

    @Override protected void onRestoreInstanceState(Bundle state) {
        super.onRestoreInstanceState(state);
        android.content.Intent pending = state.getParcelable("registration.pending", android.content.Intent.class);
        if (pending != null) resumeVerification(pending);
    }

    private void resumeVerification(android.content.Intent challenge) {
        pendingVerification = challenge;
        if (!challenge.hasExtra("registration.phone"))
            challenge.putExtra("registration.phone", input(phone).getText().toString().strip());
        setResult(RESULT_CANCELED, challenge);
        status.setText(R.string.auth_continue);
        status.setOnClickListener(v -> otp.launch(challenge));
        status.setVisibility(View.VISIBLE);
    }

    private static EditText input(TextInputLayout field) {
        return java.util.Objects.requireNonNull(field.getEditText());
    }

    private void watch(TextInputLayout field) {
        input(field).addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable value) {
                field.setError(null);
                if (field == password) confirmation.setError(null);
                if (retryAt <= SystemClock.elapsedRealtime()) status.setVisibility(View.GONE);
            }
        });
    }

    private void submit() {
        if (flow.busy() || retryAt > SystemClock.elapsedRealtime()) return;
        String number = input(phone).getText().toString();
        String address = input(email).getText().toString().strip();
        Editable secret = input(password).getText();
        Editable repeated = input(confirmation).getText();
        name.setError(AuthValidator.validName(input(name).getText().toString())
                ? null : getString(R.string.auth_register_name_error));
        phone.setError(AuthValidator.hasPhoneSyntax(number) ? null : getString(number.isBlank()
                ? R.string.auth_phone_required : R.string.auth_phone_invalid));
        email.setError(AuthValidator.validEmail(address)
                ? null : getString(R.string.auth_email_error));
        password.setError(AuthValidator.validPassword(secret)
                ? null : getString(R.string.auth_password_hint));
        confirmation.setError(AuthValidator.matches(secret, repeated)
                ? null : getString(R.string.auth_confirm_error));
        for (TextInputLayout field : new TextInputLayout[]{name, phone, email, password, confirmation}) {
            if (field.getError() != null) {
                input(field).requestFocus();
                return;
            }
        }
        pendingVerification = null;
        setResult(RESULT_CANCELED);
        status.setOnClickListener(null);
        status.setVisibility(View.GONE);
        flow.register(input(name).getText().toString(), number, address, secret.toString());
        render();
    }

    private void render() {
        submitButton.removeCallbacks(countdown);
        long remaining = retryAt - SystemClock.elapsedRealtime();
        boolean busy = flow.busy();
        for (TextInputLayout field : new TextInputLayout[]{name, phone, email, password, confirmation})
            field.setEnabled(!busy);
        submitButton.setEnabled(!busy && remaining <= 0);
        submitButton.setText(busy ? R.string.auth_register_sending : R.string.auth_register_submit);
        if (remaining > 0) {
            long seconds = (remaining + 999) / 1000;
            status.setText(seconds >= 60
                    ? getString(R.string.auth_register_wait_minutes, seconds / 60, seconds % 60)
                    : QuantityText.format(getResources(), R.plurals.auth_request_wait, seconds));
            status.setVisibility(View.VISIBLE);
            submitButton.postDelayed(countdown, Math.min(remaining, 1000));
        } else if (retryAt != 0) {
            retryAt = 0;
            status.setVisibility(View.GONE);
        }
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
        state.putLong("register.retry", retryAt);
        state.putParcelable("registration.pending", pendingVerification);
        super.onSaveInstanceState(state);
    }
}
