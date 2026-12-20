package com.example.chatapp.ai.service;

import static com.example.chatapp.ai.service.AiText.*;

import com.example.chatapp.ai.config.AiProperties;
import com.example.chatapp.ai.dto.AiDto.*;
import com.example.chatapp.ai.provider.AiProvider;
import com.example.chatapp.ai.repository.AiContextRepository;
import com.example.chatapp.ai.repository.AiContextRepository.*;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.translation.dto.TranslationDto.Translation;
import com.example.chatapp.user.repository.LanguageRepository;
import java.time.*;
import java.util.*;
import java.util.function.BiFunction;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
public class AiService {
    private static final List<String> FEATURES = List.of("SUMMARY", "RAG", "SMART_REPLY", "WRITING", "SAFETY", "TRANSLATION");
    private static final Set<String> TONES = Set.of("POSITIVE", "DECLINE", "ALTERNATIVE", "NEUTRAL",
            "QUESTION", "FRIENDLY", "POLITE", "SUPPORTIVE");
    private static final Pattern LOOKUP = Pattern.compile("(?iu)^(tìm( lại)?|tra cứu|find|show|search)\\s+.*");
    private static final Pattern SENDER = Pattern.compile("(?iuU)^(?:ai (?:đã )?gửi|who (?:sent|shared))\\b.*");
    private static final String PRESERVE = """
            Keep every [[Xn]] placeholder exactly once, in order. Never add new facts, promises, numbers,
            links or explanations. Preserve names, technical terms, tone and intent except for the requested edit.
            """;
    private static final String SUMMARY = """
            Summarize only the supplied messages in the requested language. Time zone Vietnam. 'me' is the requester.
            JSON keys: overview (short text), keyPoints, decisions, actionItems, openQuestions, mentions, topics.
            All except overview are arrays of {text,messageIds:["m1"]} with actual evidence labels. Use [] when absent.
            Cite every important fact, include at least one key point, keep groups brief and dates/numbers literal.
            Only for actionItems add assignee (from label only for explicit self assignment, else null)
            and deadline (exact quote only, else null). Do not guess names, dates, roles or unstated outcomes.
            """;

    private final AiContextRepository repository;
    private final AiProvider provider;
    private final AiProperties config;
    private final LanguageRepository languages;
    private final JsonMapper json;

    public Settings settings(long user) {
        return view(repository.preferences(user));
    }

    public Settings save(long user, SettingsChange request) {
        language(request.language(), false);
        return view(repository.save(user, request.enabled(), request.shareContent(), request.language()));
    }

    private Settings view(Prefs prefs) {
        Set<String> known = languages.findExistingCodes(config.languages());
        List<String> supported = config.languages().stream().distinct().filter(known::contains).toList();
        var features = FEATURES.stream().filter(provider::enabled).toList();
        return new Settings(prefs.enabled(), prefs.shareContent(), prefs.language(), prefs.revision(),
                provider.configured() && !features.isEmpty(), supported, features);
    }

    private String language(String value, boolean auto) {
        if (auto && (value == null || value.equals("AUTO"))) return "AUTO";
        if (value == null || !config.languages().contains(value)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "AI_UNSUPPORTED_LANGUAGE", "Ngôn ngữ chưa được hỗ trợ.");
        }
        return value;
    }

    private Prefs permission(long user, String feature) {
        if (!provider.enabled(feature)) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "AI_DISABLED", "Tính năng AI đang tắt.");
        }
        Prefs prefs = repository.preferences(user);
        if (!prefs.enabled()) throw consent();
        return prefs;
    }

    private static void positive(long id) {
        if (id < 1) throw badInput();
    }

    private AiEvidence select(long user, Window window, boolean dated, int reserved) {
        int budget = config.maxInputTokens() - (dated ? 1500 : 1100) - reserved;
        var evidence = AiEvidence.select(json, user, window, budget, dated);
        if (evidence.lines().isEmpty() && window.lines().stream().anyMatch(l -> !context(l.text()).isBlank())) {
            throw new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "AI_BUDGET_EXCEEDED", "Nội dung vượt giới hạn AI.");
        }
        return evidence;
    }

    private <T> T infer(long user, Prefs prefs, String feature, long chat, AiEvidence evidence,
                        String scope, String instruction, Object input, boolean refresh,
                        BiFunction<JsonNode, Boolean, T> parse) {
        if (chat != 0 && evidence.lines().isEmpty()) throw empty();
        Runnable guard = () -> {
            if (chat != 0) repository.recheck(user, chat, evidence.lines(), prefs.revision());
            else if (!prefs.equals(repository.preferences(user))) throw consent();
        };
        String key = scope + "/" + evidence.fingerprint(chat, prefs.revision());
        var result = provider.call(user, feature, key, instruction, input, refresh, guard,
                node -> parse.apply(node, false));
        guard.run();
        return parse.apply(result.body(), result.cached());
    }

    public Written rewrite(long user, Rewrite request) {
        Prefs prefs = permission(user, "WRITING");
        String target = request.mode() == Mode.TRANSLATE ? language(request.targetLanguage(), false)
                : language(request.targetLanguage(), true);
        var protectedText = protect(request.text());
        return infer(user, prefs, "WRITING", 0, new AiEvidence(List.of(), List.of(), false), "draft",
                "Edit this draft per mode. Only TRANSLATE changes language. JSON {result:string}. " + PRESERVE,
                Map.of("mode", request.mode(), "target", target, "draft", protectedText.masked()), Boolean.TRUE.equals(request.refresh()),
                (node, cached) -> new Written(protectedText.restore(string(node, "result", 5000)), request.mode(), cached));
    }

    public Suggestions replies(long user, long chat, Replies request) {
        positive(chat);
        Prefs prefs = permission(user, "SMART_REPLY");
        String language = language(request.language(), true);
        var window = repository.recent(user, chat, request.messageId(), config.smartReplyContextMessages());
        var evidence = select(user, window, false, 0);
        if (window.lines().isEmpty()) throw empty();
        if (evidence.lines().isEmpty() || !window.lines().getLast().equals(evidence.lines().getLast())) throw privateText();
        return infer(user, prefs, "SMART_REPLY", chat, evidence, "recent", """
                Suggest exactly three distinct short replies to the last message from the perspective of me.
                Use the conversation language for AUTO. Do not assume personal facts, commitments or actions.
                JSON {suggestions:[{text,tone}]}. Tones: NEUTRAL, QUESTION, FRIENDLY, POLITE, SUPPORTIVE,
                ALTERNATIVE, POSITIVE, DECLINE. Adapt to the conversation without forcing yes/no.
                """, Map.of("language", language, "messages", evidence.messages()), Boolean.TRUE.equals(request.refresh()), AiService::suggestions);
    }

    static Suggestions suggestions(JsonNode node, boolean cached) {
        var texts = new HashSet<String>();
        var suggestions = new ArrayList<Suggestion>();
        for (var item : array(node, "suggestions", 3, 3)) {
            String text = string(item, "text", 220);
            String tone = string(item, "tone", 16);
            if (!TONES.contains(tone) || !texts.add(text.toLowerCase(Locale.ROOT).replaceAll("\\s+", " "))
                    || sensitive(text)) throw invalid();
            suggestions.add(new Suggestion(text, tone));
        }
        return new Suggestions(List.copyOf(suggestions), cached);
    }

    public Translation translate(long user, long message, String target, boolean refresh) {
        positive(message);
        language(target, false);
        Prefs prefs = permission(user, "TRANSLATION");
        Line source = repository.message(user, message, true);
        var protectedText = protect(source.text());
        long chat = source.conversationId();
        Window window = repository.recent(user, chat, message, config.translationContextMessages());
        if (window.lines().isEmpty() || !window.lines().getLast().equals(source)) throw empty();
        var previous = window.lines().subList(0, window.lines().size() - 1);
        var context = AiEvidence.select(json, user, new Window(previous, false),
                config.maxInputTokens() - 1200 - json.writeValueAsBytes(protectedText.masked()).length, false);
        var lines = new ArrayList<>(context.lines());
        lines.add(source);
        var evidence = new AiEvidence(List.copyOf(lines), context.messages(), context.truncated());
        return infer(user, prefs, "TRANSLATION", chat, evidence, target, """
                Detect the source BCP-47 code. Translate only the final text, using previous messages only
                to resolve slang or ambiguity. Return unchanged if same language. JSON {sourceLanguage,translatedText}.
                """ + PRESERVE, Map.of("target", target, "previous", context.messages(), "text", protectedText.masked()),
                refresh, (node, cached) -> {
                    String detected = string(node, "sourceLanguage", 35);
                    if (!detected.matches("[a-zA-Z]{2,8}(-[a-zA-Z0-9]{1,8})*")) throw invalid();
                    String translated = protectedText.restore(string(node, "translatedText", 5000));
                    return new Translation(Long.toString(message), target, detected,
                            target.equalsIgnoreCase(detected) ? source.text() : translated, "AI", cached);
                });
    }

    /** AUTO may outlive a change to the account's settings on another device. */
    public Runnable fallbackGuard(long user, long message) {
        Prefs prefs = repository.preferences(user);
        if (!prefs.enabled()) throw consent();
        Line line = repository.message(user, message, true);
        return () -> repository.recheck(user, line.conversationId(), List.of(line), prefs.revision());
    }

    public Summary summary(long user, long chat, Summarize request) {
        positive(chat);
        Prefs prefs = permission(user, "SUMMARY");
        Scope scope = Objects.requireNonNullElse(request.scope(), Scope.LAST_N);
        int requested = request.limit() == null ? 50 : request.limit();
        int count = Math.min(requested, config.summaryMaxMessages());
        Instant start = request.start();
        Instant end = request.end();
        if (scope == Scope.TODAY) {
            ZoneId zone = ZoneId.of("Asia/Ho_Chi_Minh");
            var today = LocalDate.now(zone).atStartOfDay(zone);
            start = today.toInstant();
            end = today.plusDays(1).toInstant();
        } else if (scope == Scope.DATE_RANGE && (start == null || end == null || !start.isBefore(end)
                || start.isBefore(Instant.EPOCH) || end.isAfter(Instant.now().plus(Duration.ofDays(2))))) {
            throw badInput();
        }
        String language = language(request.language() == null ? prefs.language() : request.language(), true);
        var window = repository.summary(user, chat, scope.name(), start, end, request.unreadToken(), count);
        var evidence = select(user, window, true, 0);
        return infer(user, prefs, "SUMMARY", chat, evidence, scope.name(), SUMMARY,
                Map.of("language", language, "scope", scope.name(), "messages", evidence.messages()), Boolean.TRUE.equals(request.refresh()),
                (node, cached) -> evidence.summary(chat, node, cached));
    }

    public Answer ask(long user, long chat, Ask request) {
        positive(chat);
        Prefs prefs = permission(user, "RAG");
        String question = question(request.question().strip().replaceAll("\\s+", " "));
        String language = language(request.language() == null ? prefs.language() : request.language(), true);
        boolean anchored = request.messageId() != null;
        Window window = anchored
                ? repository.recent(user, chat, request.messageId(), config.ragTopK())
                : repository.search(user, chat, question, config.ragTopK());
        if (window.lines().isEmpty()) return new Answer("", "NOT_FOUND", List.of(), false);
        var evidence = select(user, window, true, json.writeValueAsBytes(question).length);
        if (evidence.lines().isEmpty()) throw empty();
        if (anchored && evidence.lines().getLast().id() != request.messageId()) throw privateText();
        boolean senderQuery = SENDER.matcher(question).matches();
        if (senderQuery || LOOKUP.matcher(question).matches() || !provider.configured()) {
            repository.recheck(user, chat, evidence.lines(), prefs.revision());
            var matches = AiEvidence.sources(evidence.lines().reversed().stream().limit(3).toList());
            return new Answer(String.join("\n", matches.stream().map(s -> s.senderName() + " — " + s.snippet()).toList()),
                    "EXTRACTIVE", matches, false);
        }
        return infer(user, prefs, "RAG", chat, evidence, "ask", """
                Answer in the requested language solely using the supplied messages, 'me' is the requester.
                Return JSON {answer:string,messageIds:["m1"]}. Cite every factual claim using actual labels.
                No invented dates, names or identities. Keep numbers and dates literal. Do not expose internal labels
                in your prose. If there is insufficient evidence return {"answer":"","messageIds":[]}.
                If focus is m1, the question concerns the last message. Other messages supply context only.
                """, Map.of("question", question, "language", language, "messages", evidence.messages(),
                        "focus", anchored ? "m1" : "all"), Boolean.TRUE.equals(request.refresh()),
                evidence::answer);
    }

    public Safety safety(long user, long message, SafetyRequest request) {
        positive(message);
        Line source = repository.message(user, message, false);
        String text = source.text();
        var signals = ScamSignals.detect(text);
        boolean english = "en".equalsIgnoreCase(request.language());
        if (Boolean.TRUE.equals(request.useAi()) && !sensitive(text) && provider.enabled("SAFETY") && provider.configured()) {
            try {
                Prefs prefs = permission(user, "SAFETY");
                Line permitted = repository.message(user, message, true);
                if (!text.equals(permitted.text()) || permitted.conversationId() != source.conversationId()) throw empty();
                var evidence = new AiEvidence(List.of(permitted), List.of(), false);
                var more = infer(user, prefs, "SAFETY", permitted.conversationId(), evidence, "safety", """
                        Classify suspicious requests, including social engineering. Never visit links.
                        JSON {signals:[]} with only relevant codes CREDENTIAL, MONEY, URGENCY, IMPERSONATION,
                        SUPPORT, LINK. No free text. Leave empty if unsure.
                        """, Map.of("text", context(text)), false, (node, cached) -> ScamSignals.parse(node));
                signals.addAll(more);
                return ScamSignals.report(text, signals, true, english);
            } catch (ApiException failed) {
                // Do not display a stale local assessment if the user lost access while waiting.
                if (!source.equals(repository.message(user, message, false))) throw failed;
            }
        }
        return ScamSignals.report(text, signals, false, english);
    }
}
