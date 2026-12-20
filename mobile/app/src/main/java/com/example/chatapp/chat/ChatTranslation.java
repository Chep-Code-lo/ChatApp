package com.example.chatapp.chat;

import android.content.res.ColorStateList;
import android.net.Uri;
import android.view.View;
import android.widget.TextView;
import android.widget.Toast;
import androidx.appcompat.app.AlertDialog;
import com.example.chatapp.R;
import com.example.chatapp.core.utils.QuantityText;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.function.LongConsumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Translation is opt-in and scoped to this conversation screen. Never replace the original. */
final class ChatTranslation {
    private final ChatActivity host;
    private final LongConsumer changed;
    private final Map<Long, Panel> panels = new HashMap<>();
    private Map<String, String> languages;
    private AlertDialog dialog;

    private static final class Panel {
        final String target;
        String label, text, status;
        boolean loading = true;

        Panel(String target) {
            this.target = target;
        }
    }

    ChatTranslation(ChatActivity host, LongConsumer changed) {
        this.host = host;
        this.changed = changed;
    }

    private boolean active() {
        return host.foreground && !host.isFinishing() && host.sessionIdentity() != null;
    }

    void show(long messageId, boolean manual) {
        Panel current = panels.get(messageId);
        if (messageId <= 0 || !active() || (current != null && current.loading)
                || (dialog != null && dialog.isShowing())) return;
        if (manual && languages != null) {
            chooseLanguage(messageId);
            return;
        }
        AlertDialog loading = new MaterialAlertDialogBuilder(host)
                .setMessage(R.string.chat_translation_loading_languages)
                .setNegativeButton(android.R.string.cancel, null).show();
        dialog = loading;
        host.runWhile(() -> active() && loading.isShowing(),
                () -> {
                    ChatData data = host.session.data;
                    Map<String, String> supported = languages == null ? languages(data) : languages;
                    String preferred = null;
                    if (!manual) {
                        try {
                            JSONObject settings = data.getShared("/users/me/settings");
                            if (settings != null) preferred = settings.optString("translationLanguage", "");
                        } catch (IOException | JSONException unavailable) {
                            // Settings are optional. Keep the manual picker available offline.
                        }
                    }
                    return android.util.Pair.create(supported, preferred);
                }, choices -> {
                    loading.dismiss();
                    languages = choices.first;
                    if (choices.second != null && languages.containsKey(choices.second)) {
                        translate(messageId, choices.second);
                    } else chooseLanguage(messageId);
                }, failure -> {
                    loading.dismiss();
                    Toast.makeText(host, R.string.chat_translation_languages_failed, Toast.LENGTH_LONG).show();
                });
    }

    static Map<String, String> languages(ChatData data) throws IOException, JSONException {
        Map<String, String> result = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        String cursor = null;
        do {
            JSONObject page = data.getShared("/translation/languages?limit=50"
                    + ChatData.parameter("cursor", cursor));
            if (page == null) throw new JSONException("Missing language page");
            JSONArray items = page.getJSONArray("items");
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.getJSONObject(i);
                String code = item.getString("code");
                Object label = item.opt("displayName");
                if (code.length() > 35 || !code.matches("[A-Za-z]+(?:-[A-Za-z0-9]+)*")
                        || !(label instanceof String) || ((String) label).isBlank()
                        || result.put(code, (String) label) != null) {
                    throw new JSONException("Invalid translation language");
                }
            }
            cursor = ChatData.cursor(page);
            if (page.getBoolean("hasMore") != (cursor != null)
                    || (cursor != null && (items.length() == 0 || !seen.add(cursor)))) {
                throw new JSONException("Invalid language page");
            }
        } while (cursor != null);
        if (result.isEmpty()) throw new JSONException("No supported languages");
        return result;
    }

    private void chooseLanguage(long id) {
        var codes = new ArrayList<>(languages.keySet());
        dialog = new MaterialAlertDialogBuilder(host)
                .setTitle(R.string.chat_translation_language)
                .setItems(languages.values().toArray(new String[0]), (picker, index) -> {
                    if (!active() || picker != dialog) return;
                    translate(id, codes.get(index));
                })
                .setNegativeButton(android.R.string.cancel, null).show();
    }

    private void translate(long id, String target) {
        Panel panel = new Panel(target);
        panel.label = host.getString(R.string.chat_translation_target, languages.get(target));
        panel.status = host.getString(R.string.chat_translation_loading);
        panels.put(id, panel);
        changed.accept(id);
        fetch(id, panel, false);
    }

    private void fetch(long id, Panel panel, boolean create) {
        String path = "/messages/" + id + "/translations";
        host.runWhile(() -> active() && panels.get(id) == panel, () -> {
            JSONObject result = create
                    ? host.session.data.postShared(path, new JSONObject().put("targetLanguage", panel.target))
                    : host.session.data.getShared(path + "?targetLanguage=" + Uri.encode(panel.target));
            if (result == null || !Long.toString(id).equals(result.opt("messageId"))
                    || !panel.target.equals(result.opt("targetLanguage"))
                    || !(result.opt("translatedText") instanceof String)
                    || result.getString("translatedText").isBlank()) {
                throw new JSONException("Invalid translation");
            }
            return result;
        }, result -> {
            String source = result.optString("sourceLanguage", "");
            if (languages.containsKey(source)) {
                panel.label = host.getString(R.string.chat_translation_pair,
                        languages.get(source), languages.get(panel.target));
            }
            panel.text = result.optString("translatedText");
            panel.status = null;
            panel.loading = false;
            changed.accept(id);
        }, failure -> {
            // GET and POST both check membership. Only a missing cache entry warrants a POST.
            if (!create && ChatActivity.httpStatus(failure) == 404) {
                fetch(id, panel, true);
                return;
            }
            panel.loading = false;
            panel.status = error(failure);
            changed.accept(id);
        });
    }

    private String error(Exception failure) {
        switch (ChatActivity.httpStatus(failure)) {
            case 400: return host.getString(R.string.chat_translation_invalid);
            case 403:
            case 404: return host.getString(R.string.chat_translation_not_found);
            case 429:
                int wait = ChatActivity.retryAfterSeconds(failure);
                return wait > 0 ? QuantityText.format(host.getResources(), R.plurals.chat_translation_wait, wait)
                        : host.getString(R.string.chat_translation_limited);
            case 503: return host.getString(R.string.chat_translation_unavailable);
            default: return host.getString(R.string.chat_translation_failed);
        }
    }

    void bind(View root, long id, boolean own) {
        Panel panel = panels.get(id);
        View container = root.findViewById(R.id.chatTranslationPanel);
        MaterialButton button = root.findViewById(R.id.chatTranslateMessage);
        container.setVisibility(panel == null ? View.GONE : View.VISIBLE);
        button.setVisibility(panel == null ? View.GONE : View.VISIBLE);
        if (panel == null) {
            button.setOnClickListener(null);
            return;
        }
        TextView pair = root.findViewById(R.id.chatTranslationPair);
        TextView status = root.findViewById(R.id.chatTranslationStatus);
        TextView translated = root.findViewById(R.id.chatTranslationText);
        TextView attribution = root.findViewById(R.id.chatTranslationAttribution);
        int metadata = host.getColor(own ? R.color.chat_outgoing_metadata : R.color.luma_secondary);
        int body = host.getColor(own ? R.color.chat_outgoing_text : R.color.luma_text);
        pair.setTextColor(metadata);
        androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(pair, ColorStateList.valueOf(metadata));
        pair.setText(panel.label);
        status.setTextColor(body);
        status.setText(panel.status);
        status.setVisibility(panel.status == null ? View.GONE : View.VISIBLE);
        translated.setTextColor(body);
        translated.setText(panel.text);
        translated.setVisibility(panel.text == null ? View.GONE : View.VISIBLE);
        attribution.setTextColor(metadata);
        attribution.setVisibility(translated.getVisibility());
        int action = host.getColor(own ? R.color.chat_outgoing_text : R.color.chat_translation_action);
        button.setTextColor(action);
        button.setIconTint(ColorStateList.valueOf(action));
        button.setText(panel.text == null ? R.string.chat_close : R.string.chat_translation_hide);
        button.setOnClickListener(view -> {
            if (panels.remove(id, panel)) changed.accept(id);
        });
    }

    void close() {
        if (dialog != null) dialog.dismiss();
        dialog = null;
        for (long id : new ArrayList<>(panels.keySet())) {
            if (panels.get(id).loading) {
                panels.remove(id);
                changed.accept(id);
            }
        }
    }
}
