package com.example.chatapp.auth;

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

public class RegisterActivity extends AppCompatActivity {
    private TextInputLayout name, phone, email, password, confirmation;
    private View status;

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
        phone = findViewById(R.id.authPhoneLayout);
        email = findViewById(R.id.authEmailLayout);
        password = findViewById(R.id.authPasswordLayout);
        confirmation = findViewById(R.id.authConfirmPasswordLayout);
        for (TextInputLayout field : new TextInputLayout[]{name, phone, email, password, confirmation}) {
            watch(field);
        }
        findViewById(R.id.authRegisterSubmit).setOnClickListener(v -> submit());
        input(confirmation).setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            submit();
            return true;
        });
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
                status.setVisibility(View.GONE);
            }
        });
    }

    private void submit() {
        String number = input(phone).getText().toString();
        Editable secret = input(password).getText();
        Editable repeated = input(confirmation).getText();
        name.setError(AuthValidator.validName(input(name).getText().toString())
                ? null : getString(R.string.auth_register_name_error));
        phone.setError(AuthValidator.hasPhoneSyntax(number) ? null : getString(number.isBlank()
                ? R.string.auth_phone_required : R.string.auth_phone_invalid));
        email.setError(AuthValidator.validEmail(input(email).getText().toString())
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
        // Only a server-issued challenge can start OTP verification.
        status.setVisibility(View.VISIBLE);
    }
}
