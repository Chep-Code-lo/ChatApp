package com.example.chatapp.auth.profile;

import android.os.Bundle;
import android.widget.RadioGroup;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.core.os.LocaleListCompat;
import androidx.lifecycle.ViewModelProvider;
import com.example.chatapp.R;
import org.json.JSONObject;

public class SettingsActivity extends AccountScreen {
    private static final java.util.List<String> CODES = java.util.List.of(
            "vi", "en", "ja", "ko", "zh-Hans", "zh-Hant", "fr", "de", "th", "es");
    private AccountWork work;
    private RadioGroup theme;
    private Spinner app, translation;
    private TextView save;
    private boolean loaded;
    private String originalApp, originalTranslation;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        work = new ViewModelProvider(this).get(AccountWork.class);
        if (!work.active()) { finish(); return; }
        setup(R.layout.auth_activity_settings, R.string.auth_settings_title);
        theme = findViewById(R.id.authTheme);
        app = findViewById(R.id.authAppLanguage);
        translation = findViewById(R.id.authTranslationLanguage);
        save = findViewById(R.id.authApply);
        if (state != null) {
            loaded = state.getBoolean("loaded");
            originalApp = state.getString("app");
            originalTranslation = state.getString("translation");
        }
        work.result.observe(this, result -> {
            if (result == null) return;
            if (!work.active()) { finish(); return; }
            work.consume();
            if (result.error != 0) {
                Toast.makeText(this, result.error, Toast.LENGTH_LONG).show();
            } else if (loaded) {
                Toast.makeText(this, R.string.auth_settings_saved, Toast.LENGTH_SHORT).show();
                finish();
                apply(result.data);
                return;
            } else {
                loaded = true;
                String mode = result.data.optString("theme");
                theme.check(mode.equals("DARK") ? R.id.authDark
                        : mode.equals("LIGHT") ? R.id.authLight : R.id.authSystem);
                originalApp = result.data.optString("appLanguage");
                originalTranslation = result.data.optString("translationLanguage");
                select(app, originalApp);
                select(translation, originalTranslation);
            }
            render();
        });
        save.setOnClickListener(v -> {
            if (!loaded) work.start(AccountApi::settings);
            else {
                int id = theme.getCheckedRadioButtonId();
                String mode = id == R.id.authDark ? "DARK" : id == R.id.authLight ? "LIGHT" : "SYSTEM";
                String language = selected(app, originalApp);
                String target = selected(translation, originalTranslation);
                work.start(api -> api.settings(mode, language, target));
            }
            render();
        });
        if (!loaded && !work.busy()) work.start(AccountApi::settings);
        if (loaded) {
            select(app, originalApp);
            select(translation, originalTranslation);
        }
        render();
    }

    private void select(Spinner spinner, String code) {
        int index = CODES.indexOf(code);
        if (index < 0) {
            String[] options = getResources().getStringArray(R.array.auth_language_options);
            String[] extended = java.util.Arrays.copyOf(options, options.length + 1);
            extended[options.length] = code;
            android.widget.ArrayAdapter<String> adapter = new android.widget.ArrayAdapter<>(this,
                    android.R.layout.simple_spinner_item, extended);
            adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            spinner.setAdapter(adapter);
            index = options.length;
        }
        spinner.setSelection(index);
    }

    private static String selected(Spinner spinner, String original) {
        int index = spinner.getSelectedItemPosition();
        return index >= 0 && index < CODES.size() ? CODES.get(index) : original;
    }

    private void render() {
        boolean editable = loaded && !work.busy();
        for (int i = 0; i < theme.getChildCount(); i++) theme.getChildAt(i).setEnabled(editable);
        app.setEnabled(editable);
        translation.setEnabled(editable);
        save.setEnabled(!work.busy());
        save.setText(work.busy() ? R.string.auth_account_wait
                : loaded ? R.string.auth_save_profile : R.string.chat_retry);
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        out.putBoolean("loaded", loaded);
        out.putString("app", originalApp);
        out.putString("translation", originalTranslation);
        super.onSaveInstanceState(out);
    }

    public static void apply(JSONObject settings) {
        String value = settings.optString("theme");
        int mode = "DARK".equals(value) ? AppCompatDelegate.MODE_NIGHT_YES
                : "LIGHT".equals(value) ? AppCompatDelegate.MODE_NIGHT_NO
                : AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
        if (AppCompatDelegate.getDefaultNightMode() != mode) AppCompatDelegate.setDefaultNightMode(mode);
        String code = settings.optString("appLanguage");
        if (CODES.contains(code)) {
            LocaleListCompat locales = LocaleListCompat.forLanguageTags(code);
            if (!locales.equals(AppCompatDelegate.getApplicationLocales()))
                AppCompatDelegate.setApplicationLocales(locales);
        }
    }
}
