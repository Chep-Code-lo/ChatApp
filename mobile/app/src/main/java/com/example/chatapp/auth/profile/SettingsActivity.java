package com.example.chatapp.auth.profile;

import android.content.Intent;
import android.os.Bundle;
import android.widget.RadioGroup;
import android.widget.Spinner;
import androidx.appcompat.app.AppCompatDelegate;
import com.example.chatapp.R;

public class SettingsActivity extends AccountScreen {
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        setup(R.layout.auth_activity_settings, R.string.auth_settings_title);
        RadioGroup theme = findViewById(R.id.authTheme);
        Spinner app = findViewById(R.id.authAppLanguage);
        Spinner translation = findViewById(R.id.authTranslationLanguage);
        if (state == null) {
            int mode = getIntent().getIntExtra("theme", -1);
            theme.check(mode == AppCompatDelegate.MODE_NIGHT_YES ? R.id.authDark
                    : mode == AppCompatDelegate.MODE_NIGHT_NO ? R.id.authLight : R.id.authSystem);
            app.setSelection(getIntent().getIntExtra("language", 0));
            translation.setSelection(getIntent().getIntExtra("translation", 1));
        }
        findViewById(R.id.authApply).setOnClickListener(v -> {
            int selection = theme.getCheckedRadioButtonId();
            int mode = selection == R.id.authDark ? AppCompatDelegate.MODE_NIGHT_YES
                    : selection == R.id.authLight ? AppCompatDelegate.MODE_NIGHT_NO
                    : AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
            setResult(RESULT_OK, new Intent().putExtra("theme", mode)
                    .putExtra("language", app.getSelectedItemPosition())
                    .putExtra("translation", translation.getSelectedItemPosition()));
            finish();
        });
    }
}
