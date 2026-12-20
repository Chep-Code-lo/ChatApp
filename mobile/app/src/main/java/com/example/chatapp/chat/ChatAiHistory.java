package com.example.chatapp.chat;

import android.widget.EditText;
import com.example.chatapp.R;
import com.example.chatapp.core.utils.QuantityText;
import com.google.android.material.datepicker.MaterialDatePicker;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.FormatStyle;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongConsumer;
import org.json.JSONArray;
import org.json.JSONObject;

/** Only server-authorized source ids are passed to the existing in-room history navigator. */
final class ChatAiHistory {
    // The backend interprets TODAY, summary timestamps and relative RAG dates in Vietnam.
    private static final ZoneId CHAT_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private final ChatAi ai;
    private final LongConsumer locate;
    private MaterialDatePicker<androidx.core.util.Pair<Long, Long>> dates;
    private EditText question;

    ChatAiHistory(ChatAi ai, LongConsumer locate) {
        this.ai = ai;
        this.locate = locate;
    }

    void summaries() {
        ai.page(R.string.ai_summary);
        ai.sheet.action(R.string.ai_unread, this::unread);
        ai.sheet.action(R.string.ai_today, () -> summary("TODAY", 200, Map.of(), false));
        ai.sheet.action(R.string.ai_last50, () -> summary("LAST_N", 50, Map.of(), false));
        ai.sheet.action(R.string.ai_last100, () -> summary("LAST_N", 100, Map.of(), false));
        ai.sheet.action(R.string.ai_dates, this::dateRange);
        ai.sheet.action(R.string.ai_related, () -> summary("RELATED_TO_ME", 100, Map.of(), false));
    }

    void unread() {
        if (ai.state.unreadToken == null) {
            ai.error(R.string.ai_summary, R.string.ai_no_unread, this::summaries);
            return;
        }
        summary("UNREAD", 200, Map.of("unreadToken", ai.state.unreadToken), false);
    }

    // MaterialDatePicker encodes a calendar day at UTC midnight, not at the device's midnight.
    static Map<String, String> summaryRange(long firstDay, long lastDay) {
        LocalDate first = Instant.ofEpochMilli(firstDay).atZone(ZoneOffset.UTC).toLocalDate();
        LocalDate last = Instant.ofEpochMilli(lastDay).atZone(ZoneOffset.UTC).toLocalDate();
        return Map.of("start", first.atStartOfDay(CHAT_ZONE).toInstant().toString(),
                "end", last.plusDays(1).atStartOfDay(CHAT_ZONE).toInstant().toString());
    }

    private void dateRange() {
        if (ai.host.getSupportFragmentManager().isStateSaved()) return;
        var constraints = new com.google.android.material.datepicker.CalendarConstraints.Builder()
                .setValidator(com.google.android.material.datepicker.DateValidatorPointBackward.before(
                        LocalDate.now(CHAT_ZONE).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())).build();
        dates = MaterialDatePicker.Builder.dateRangePicker().setTitleText(R.string.ai_dates)
                .setCalendarConstraints(constraints).build();
        dates.addOnPositiveButtonClickListener(range ->
                summary("DATE_RANGE", 200, summaryRange(range.first, range.second), false));
        dates.show(ai.host.getSupportFragmentManager(), "ai-dates");
    }

    private void summary(String scope, int limit, Map<String, String> extra, boolean refresh) {
        if (!ai.context()) return;
        Map<String, Object> request = new LinkedHashMap<>(extra);
        request.put("scope", scope);
        request.put("limit", limit);
        request.put("refresh", refresh);
        request.put("language", ai.settings.language());
        Runnable retry = () -> summary(scope, limit, extra, true);
        ai.fetch(R.string.ai_summary, ai.path + "summary", "POST", request, retry, data -> {
            if (ChatData.id(data, "conversationId") != ai.room || data.optInt("messageCount") <= 0
                    || data.optString("overview", "").isBlank()) {
                ai.error(R.string.ai_summary, R.string.ai_empty, retry);
                return;
            }
            if ("UNREAD".equals(scope)) ai.dismissBanner();
            ai.page(R.string.ai_summary);
            ai.sheet.text(QuantityText.format(ai.host.getResources(), data.optBoolean("truncated") ? R.plurals.ai_truncated
                    : R.plurals.ai_scope, data.optInt("messageCount")));
            StringBuilder copy = new StringBuilder(data.optString("overview"));
            ai.sheet.label(R.string.ai_overview);
            ai.sheet.text(copy.toString());
            section(data, "keyPoints", R.string.ai_points, copy);
            section(data, "decisions", R.string.ai_decisions, copy);
            section(data, "actionItems", R.string.ai_tasks, copy);
            section(data, "openQuestions", R.string.ai_open, copy);
            section(data, "mentions", R.string.ai_mentions, copy);
            section(data, "topics", R.string.ai_topics, copy);
            ai.sheet.copy(copy.toString());
            ai.sheet.action(R.string.ai_regenerate, retry);
            sources(data);
        });
    }

    private void section(JSONObject data, String name, int label, StringBuilder copy) {
        JSONArray items = data.optJSONArray(name);
        if (items == null || items.length() == 0) return;
        ai.sheet.label(label);
        copy.append("\n\n").append(ai.host.getString(label));
        for (int i = 0; i < items.length(); i++) {
            JSONObject item = items.optJSONObject(i);
            if (item == null) continue;
            String text = item.optString("text");
            if (!item.isNull("assigneeUserId")) {
                text += "\n" + ai.host.getString(R.string.ai_assignee, item.optString("assigneeUserId"));
            }
            if (!item.isNull("deadline")) text += "\n" + ai.host.getString(R.string.ai_deadline, item.optString("deadline"));
            copy.append("\n• ").append(text);
            JSONArray ids = item.optJSONArray("messageIds");
            long first = ids == null || ids.length() == 0 ? 0 : sourceId(ids.optString(0));
            if (first > 0) jump(ai.host.getString(R.string.ai_jump, text), first).setMaxLines(Integer.MAX_VALUE);
            else ai.sheet.text(text);
        }
    }

    private static long sourceId(String value) {
        try { return Long.parseLong(value); }
        catch (NumberFormatException invalid) { return 0; }
    }

    void askAbout(MessageRow row) {
        ask(ai.host.getString(R.string.ai_about), row.id);
    }

    void ask(String initial) { ask(initial, 0); }

    private void ask(String initial, long anchor) {
        ai.page(R.string.ai_ask);
        question = ai.sheet.question(initial);
        ai.sheet.text(ai.host.getString(R.string.ai_question_note));
        ai.sheet.action(R.string.ai_ask_button, () -> {
            String query = question.getText().toString().strip();
            if (query.isBlank()) { question.setError(ai.host.getString(R.string.ai_input_error)); return; }
            answer(query, anchor, false);
        });
        ai.sheet.label(R.string.ai_examples);
        for (String prompt : ai.host.getResources().getStringArray(R.array.ai_questions)) {
            ai.sheet.action(prompt, () -> {
                question.setText(prompt);
                question.setSelection(prompt.length());
            });
        }
    }

    private void answer(String query, long anchor, boolean refresh) {
        ai.state.question = query;
        question = null;
        if (!ai.context()) return;
        Runnable retry = () -> answer(query, anchor, true);
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("question", query);
        request.put("language", ai.settings.language());
        request.put("refresh", refresh);
        // Never turn the original message text into the question. The server checks author consent first.
        if (anchor > 0) request.put("messageId", Long.toString(anchor));
        ai.fetch(R.string.ai_ask, ai.path + "ask", "POST", request, retry, result -> {
            ai.page(R.string.ai_ask);
            ai.sheet.text(query);
            String mode = result.optString("mode");
            String answer = result.optString("answer", "");
            JSONArray references = result.optJSONArray("sources");
            if ("NOT_FOUND".equals(mode)) {
                ai.sheet.text(ai.host.getString(R.string.ai_not_found));
            } else if (answer.isBlank() || references == null || references.length() == 0) {
                ai.error(R.string.ai_ask, R.string.ai_invalid, retry);
                return;
            } else {
                ai.sheet.label("EXTRACTIVE".equals(mode) ? R.string.ai_extracts : R.string.ai_answer);
                ai.sheet.text(answer);
                ai.sheet.copy(answer);
            }
            ai.sheet.action(R.string.ai_follow_up, () -> ask("", anchor));
            ai.sheet.action(R.string.ai_regenerate, retry);
            sources(result);
        });
    }

    private void sources(JSONObject data) {
        JSONArray sources = data.optJSONArray("sources");
        if (sources == null || sources.length() == 0) return;
        ai.sheet.label(R.string.ai_sources);
        sourcePage(sources, 0);
    }

    private void sourcePage(JSONArray sources, int from) {
        DateTimeFormatter time = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)
                .withLocale(ai.host.getResources().getConfiguration().getLocales().get(0)).withZone(ZoneId.systemDefault());
        int end = Math.min(from + 8, sources.length());
        for (int i = from; i < end; i++) {
            JSONObject source = sources.optJSONObject(i);
            long id = ChatData.id(source, "messageId");
            if (id == 0) continue;
            String timestamp = source.optString("createdAt", "");
            try { timestamp = time.format(Instant.parse(timestamp)); }
            catch (java.time.DateTimeException ignored) { /* Keep the server's original timestamp. */ }
            jump(ai.host.getString(R.string.ai_source, source.optString("senderName"), timestamp,
                    source.optString("snippet")), id);
        }
        if (end < sources.length()) {
            var more = ai.sheet.button(ai.host.getString(R.string.ai_more_sources));
            more.setOnClickListener(v -> {
                v.setVisibility(android.view.View.GONE);
                sourcePage(sources, end);
            });
        }
    }

    private android.widget.TextView jump(String text, long id) {
        return ai.sheet.action(text, () -> {
            ai.sheet.close();
            locate.accept(id);
        });
    }

    void stop() {
        if (question != null) ai.state.question = question.getText().toString();
        if (dates != null) {
            dates.clearOnPositiveButtonClickListeners();
            dates.dismissAllowingStateLoss();
        }
    }
}
