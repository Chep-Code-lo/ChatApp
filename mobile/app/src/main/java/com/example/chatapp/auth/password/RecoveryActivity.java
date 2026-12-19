package com.example.chatapp.auth.password;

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

abstract class RecoveryActivity extends AppCompatActivity {
    TextView status, submitButton;

    final void setup(int layout, int title) {
        WindowCompat.enableEdgeToEdge(getWindow());
        setContentView(layout);
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.screenRoot), (v, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout() | WindowInsetsCompat.Type.ime());
            v.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return insets;
        });
        ((TextView) findViewById(R.id.toolbarTitle)).setText(title);
        findViewById(R.id.backButton).setOnClickListener(v -> finish());
        status = findViewById(R.id.authRecoveryStatus);
        submitButton = findViewById(R.id.authRecoverySubmit);
        submitButton.setOnClickListener(v -> submit());
    }

    final EditText bind(TextInputLayout field, boolean last) {
        EditText input = java.util.Objects.requireNonNull(field.getEditText());
        input.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable value) {
                field.setError(null);
                status.setVisibility(View.GONE);
                onEdit(field);
            }
        });
        if (last) input.setOnEditorActionListener((v, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            submit();
            return true;
        });
        return input;
    }

    void onEdit(TextInputLayout field) {}

    final void show(int message) {
        status.setText(message);
        status.setVisibility(View.VISIBLE);
    }

    abstract void submit();
}
