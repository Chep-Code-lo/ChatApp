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

    void stop() { if (picker != null) picker.dismiss(); }

    private void fetch(int title, String path, String method, Map<String, ?> body, Runnable retry, Consumer<JSONObject> done) {
        sheet.loading(title);
        requests.send(path, method, body, (json, error) -> {
            if (error == null) { done.accept(json); return; }
            if ("PUT".equals(method) && ChatActivity.httpStatus(error) == 409) {
                Toast.makeText(host, R.string.ai_settings_changed, Toast.LENGTH_LONG).show();
                open();
                return;
            }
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

    private void render(JSONObject data) {
        sheet.page(R.string.ai_settings);
        sheet.text(host.getString(R.string.ai_privacy));
        if (!data.optBoolean("available")) sheet.text(host.getString(R.string.ai_unavailable));
        MaterialSwitch enabled = sheet.toggle(R.string.ai_enabled, data.optBoolean("enabled"));
        MaterialSwitch share = sheet.toggle(R.string.ai_share, data.optBoolean("shareContent"));
        if (prefix != null) sheet.label(R.string.ai_this_chat);
        MaterialSwitch allow = sheet.toggle(R.string.ai_context, context() && enabled.isChecked());
        if (prefix == null) allow.setVisibility(View.GONE);
        Runnable update = () -> {
            allow.setEnabled(enabled.isChecked());
            if (!allow.isEnabled()) allow.setChecked(false);
        };
        enabled.setOnCheckedChangeListener((v, checked) -> update.run());
        update.run();
        Map<String, String> languages = languages(data);
        String[] codes = languages.keySet().toArray(new String[0]);
        String[] language = {data.optString("language", "vi")};
        String selected = languages.get(language[0]);
        if (selected == null && codes.length > 0) language[0] = codes[0];
        sheet.label(R.string.ai_language);
        MaterialButton select = sheet.button(languages.getOrDefault(language[0], language[0]));
        select.setEnabled(codes.length > 0);
        select.setOnClickListener(v -> picker = new MaterialAlertDialogBuilder(host)
                .setTitle(R.string.ai_language).setItems(languages.values().toArray(new String[0]), (dialog, index) -> {
                    language[0] = codes[index];
                    select.setText(languages.get(language[0]));
                }).setNegativeButton(android.R.string.cancel, null).show());
        sheet.action(R.string.ai_save, () -> {
            boolean use = enabled.isChecked();
            boolean room = use && allow.isChecked();
            // A failed revocation must still stop local processing immediately.
            stopSuggestions.run();
            SharedPreferences.Editor local = prefs.edit();
            if (!use) {
                for (String key : prefs.getAll().keySet()) if (key.startsWith(account)) local.remove(key);
            } else if (prefix != null && !room) {
                // Revoke immediately, but keep an existing grant while an unrelated save is pending.
                local.remove(prefix + "context");
            }
            local.apply();
            fetch(R.string.ai_settings, PATH, "PUT", Map.of("enabled", use, "shareContent", share.isChecked(),
                    "language", language[0], "expectedRevision", data.optLong("revision", -1)), this::open, saved -> {
                boolean active = room && saved.optBoolean("enabled");
                SharedPreferences.Editor updatePrefs = prefs.edit();
                if (prefix != null) updatePrefs.putBoolean(prefix + "context", active);
                updatePrefs.putString(account + "language", saved.optString("language", language[0])).apply();
                sheet.close();
                Toast.makeText(host, R.string.ai_saved, Toast.LENGTH_SHORT).show();
            });
        });
    }
}
