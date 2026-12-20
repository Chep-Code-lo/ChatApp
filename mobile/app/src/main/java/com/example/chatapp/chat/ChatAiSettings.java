package com.example.chatapp.chat;

import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.example.chatapp.R;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.materialswitch.MaterialSwitch;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** The server remains authoritative for account consent. Room overrides can only restrict it. */
public final class ChatAiSettings {
    static final String PATH = "/ai/settings";
    private final ChatActivity host;
    private final ChatAiSheet sheet;
    private final ChatAiRequests requests;
    private final Runnable stopSuggestions;
    private AlertDialog picker;
    private final SharedPreferences prefs;
    private final String prefix;
    private final String account;

    public static void bindProfile(ChatActivity host, View entry) {
        ChatAiRequests requests = new ChatAiRequests(host);
        ChatAiSheet sheet = new ChatAiSheet(host, requests::cancel);
        ChatAiSettings settings = new ChatAiSettings(host, sheet, requests, 0, () -> {});
        entry.setOnClickListener(v -> settings.open());
        host.getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override public void onStop(LifecycleOwner owner) {
                requests.cancel();
                settings.stop();
                sheet.close();
            }
        });
    }

    ChatAiSettings(ChatActivity host, ChatAiSheet sheet, ChatAiRequests requests, long room, Runnable stopSuggestions) {
        this.host = host;
        this.sheet = sheet;
        this.requests = requests;
        this.stopSuggestions = stopSuggestions;
        prefs = host.getSharedPreferences("assistant_options", Context.MODE_PRIVATE);
        account = host.accountId() + ".";
        prefix = room == 0 ? null : account + room + ".";
    }

    String language() { return prefs.getString(account + "language", "AUTO"); }

    String displayLanguage() {
        String preferred = language();
        return "AUTO".equals(preferred) ? host.getResources().getConfiguration().getLocales().get(0).getLanguage()
                : preferred;
    }
    boolean context() { return prefix != null && prefs.getBoolean(prefix + "context", false); }
    boolean auto() { return context() && prefs.getBoolean(prefix + "auto", false); }
    boolean fallback() { return prefix != null && prefs.getBoolean(prefix + "fallback", false); }
    String mode() { return fallback() ? "AUTO" : "AI"; }

    void stop() { if (picker != null) picker.dismiss(); }

    private void fetch(int title, String path, String method, Map<String, ?> body, Runnable retry, Consumer<JSONObject> done) {
        sheet.loading(title);
        requests.send(path, method, body, (json, error) -> {
            if (error == null) { done.accept(json); return; }
            sheet.page(title);
            sheet.text(host.getString(ChatAiRequests.message(error)));
            sheet.action(R.string.chat_retry, retry);
        });
    }

    void open() {
        fetch(R.string.ai_settings, PATH, "GET", null, this::open, this::render);
    }

    private Map<String, String> languages(JSONObject settings) {
        Map<String, String> options = new LinkedHashMap<>();
        JSONArray codes = settings.optJSONArray("languages");
        Locale ui = host.getResources().getConfiguration().getLocales().get(0);
        for (int i = 0; codes != null && i < codes.length(); i++) {
            String code = codes.optString(i, "");
            if (code.matches("[a-z]{2,3}(-[A-Za-z0-9]+)*")) {
                options.put(code, Locale.forLanguageTag(code).getDisplayName(ui));
            }
        }
        return options;
    }

    void chooseLanguage(Consumer<String> picked) {
        fetch(R.string.ai_target, PATH, "GET", null, () -> chooseLanguage(picked), settings -> {
            Map<String, String> choices = languages(settings);
            sheet.page(R.string.ai_target);
            if (choices.isEmpty()) sheet.text(host.getString(R.string.ai_language_error));
            choices.forEach((code, name) -> sheet.action(name, () -> picked.accept(code)));
        });
    }

    private void render(JSONObject data) {
        sheet.page(R.string.ai_settings);
        sheet.text(host.getString(R.string.ai_privacy));
        if (!data.optBoolean("available")) sheet.text(host.getString(R.string.ai_unavailable));
        MaterialSwitch enabled = sheet.toggle(R.string.ai_enabled, data.optBoolean("enabled"));
        MaterialSwitch share = sheet.toggle(R.string.ai_share, data.optBoolean("shareContent"));
        if (prefix != null) sheet.label(R.string.ai_this_chat);
        MaterialSwitch allow = sheet.toggle(R.string.ai_context, context() && enabled.isChecked());
        MaterialSwitch auto = sheet.toggle(R.string.ai_auto, auto() && allow.isChecked());
        MaterialSwitch fallback = sheet.toggle(R.string.ai_fallback, fallback() && allow.isChecked());
        if (prefix == null) {
            allow.setVisibility(View.GONE);
            auto.setVisibility(View.GONE);
            fallback.setVisibility(View.GONE);
        }
        Runnable update = () -> {
            allow.setEnabled(enabled.isChecked());
            if (!allow.isEnabled()) allow.setChecked(false);
            if (!allow.isChecked()) { auto.setChecked(false); fallback.setChecked(false); }
            auto.setEnabled(allow.isChecked());
            fallback.setEnabled(allow.isChecked());
        };
        enabled.setOnCheckedChangeListener((v, checked) -> update.run());
        allow.setOnCheckedChangeListener((v, checked) -> update.run());
        update.run();
        if (prefix != null) sheet.text(host.getString(R.string.ai_auto_note));
        Map<String, String> languages = languages(data);
        String[] codes = languages.keySet().toArray(new String[0]);
        String[] language = {data.optString("language", "vi")};
        String selected = languages.get(language[0]);
        if (selected == null && codes.length > 0) language[0] = codes[0];
        sheet.label(R.string.ai_language);
        MaterialButton select = sheet.button(languages.getOrDefault(language[0], language[0]));
        select.setEnabled(codes.length > 0);
        select.setOnClickListener(v -> picker = new MaterialAlertDialogBuilder(host)
                .setTitle(R.string.ai_target).setItems(languages.values().toArray(new String[0]), (dialog, index) -> {
                    language[0] = codes[index];
                    select.setText(languages.get(language[0]));
                }).setNegativeButton(android.R.string.cancel, null).show());
        sheet.action(R.string.ai_save, () -> {
            boolean use = enabled.isChecked();
            boolean room = use && allow.isChecked();
            boolean translate = room && auto.isChecked();
            boolean standard = room && fallback.isChecked();
            // A failed revocation must still stop local processing immediately.
            stopSuggestions.run();
            SharedPreferences.Editor local = prefs.edit();
            if (!use) {
                for (String key : prefs.getAll().keySet()) if (key.startsWith(account)) local.remove(key);
            } else if (prefix != null) {
                local.remove(prefix + "auto").remove(prefix + "context");
            }
            local.apply();
            fetch(R.string.ai_settings, PATH, "PUT", Map.of("enabled", use, "shareContent", share.isChecked(),
                    "language", language[0]), this::open, saved -> {
                boolean active = room && saved.optBoolean("enabled");
                SharedPreferences.Editor updatePrefs = prefs.edit();
                if (prefix != null) {
                    updatePrefs.putBoolean(prefix + "context", active).putBoolean(prefix + "auto", active && translate)
                            .putBoolean(prefix + "fallback", active && standard);
                }
                updatePrefs.putString(account + "language", saved.optString("language", language[0])).apply();
                sheet.close();
                Toast.makeText(host, R.string.ai_saved, Toast.LENGTH_SHORT).show();
            });
        });
    }
}
