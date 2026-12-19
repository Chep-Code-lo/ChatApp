package com.example.chatapp.auth.password;

import com.example.chatapp.auth.AuthValidator;

import android.content.ActivityNotFoundException;
import android.os.Bundle;
import android.widget.EditText;

import com.example.chatapp.R;
import com.google.android.material.textfield.TextInputLayout;

public class ForgotPasswordActivity extends RecoveryActivity {
    private TextInputLayout phoneLayout;
    private EditText phone;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setup(R.layout.auth_activity_forgot_password, R.string.auth_forgot_title);
        phoneLayout = findViewById(R.id.authRecoveryPhoneLayout);
        phone = bind(phoneLayout, true);
    }

    @Override void submit() {
        String number = phone.getText().toString();
        if (!AuthValidator.hasPhoneSyntax(number)) {
            phoneLayout.setError(getString(number.isBlank()
                    ? R.string.auth_phone_required : R.string.auth_phone_invalid));
            phone.requestFocus();
            return;
        }
        show(R.string.auth_forgot_offline);
    }

    // Only for a successful 202 response from /auth/password/forgot.
    void onChallengeReceived(String id, String purpose) {
        if (isFinishing() || isDestroyed()) return;
        try {
            OtpChallenge challenge = OtpChallenge.issued(id, purpose, System.currentTimeMillis());
            if (challenge.purpose != OtpChallenge.Purpose.RESET_PASSWORD) {
                show(R.string.auth_otp_missing);
                return;
            }
            startActivity(OtpActivity.intent(this, challenge));
        } catch (IllegalArgumentException invalid) {
            show(R.string.auth_otp_missing);
        } catch (ActivityNotFoundException missing) {
            show(R.string.auth_recovery_missing);
        }
    }
}
