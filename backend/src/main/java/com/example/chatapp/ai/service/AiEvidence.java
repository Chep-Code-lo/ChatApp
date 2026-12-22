package com.example.chatapp.ai.service;

import static com.example.chatapp.ai.service.AiText.*;

import com.example.chatapp.ai.dto.AiDto.*;
import com.example.chatapp.ai.repository.AiContextRepository.Line;
import com.example.chatapp.ai.repository.AiContextRepository.Window;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Only short labels cross the provider boundary. All public IDs and metadata come from the database. */
record AiEvidence(List<Line> lines, List<Map<String, String>> messages, boolean truncated) {
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm")
            .withZone(ZoneId.of("Asia/Ho_Chi_Minh"));
    private static final Pattern CLAIM = Pattern.compile("\\d+(?:[./:-]\\d+)*");
    private static final Pattern TAKES_TASK = Pattern.compile(
            "(?iuU)\\b(i will|i'll|i am responsible|tôi sẽ|mình sẽ|tớ sẽ|mình nhận|tôi nhận|em nhận|em sẽ|để mình)\\b");

    static AiEvidence select(JsonMapper json, long user, Window window, int budget, boolean includeTime) {
        var lines = new ArrayList<Line>();
        var data = new ArrayList<Map<String, String>>();
        var authors = new HashMap<Long, String>();
        for (Line line : window.lines().reversed()) {
            String text = context(line.text());
            if (text.isBlank()) continue;
            String actor = line.senderId() == user ? "me" :
                    authors.computeIfAbsent(line.senderId(), k -> "u" + (authors.size() + 1));
            var entry = new LinkedHashMap<String, String>();
            entry.put("id", "m" + (lines.size() + 1));
            entry.put("from", actor);
            if (includeTime) entry.put("at", DATE.format(line.createdAt()));
            entry.put("text", text);
            int cost = json.writeValueAsBytes(entry).length + 3;
            if (cost > budget) break;
            budget -= cost;
            lines.add(line);
            data.add(entry);
        }
        return new AiEvidence(List.copyOf(lines.reversed()), List.copyOf(data.reversed()),
                window.truncated() || lines.size() < window.lines().size());
    }

    String fingerprint(long chat, long revision) {
        var key = new StringBuilder().append(chat).append('/').append(revision);
        for (Line line : lines) key.append('/').append(line.id()).append(':').append(line.revision());
        return key.toString();
    }

    private Line resolve(String label) {
        for (int i = 0; i < messages.size(); i++) {
            if (messages.get(i).get("id").equals(label)) return lines.get(i);
        }
        throw invalid();
    }

    private List<Line> citations(JsonNode node, int min) {
        var result = new LinkedHashSet<Line>();
        for (var label : array(node, "messageIds", min, 10)) {
            if (!result.add(resolve(string(label, 8)))) throw invalid();
        }
        return List.copyOf(result);
    }

    static List<Source> sources(Collection<Line> cited) {
        return cited.stream().map(line -> {
            String text = context(line.text());
            int length = text.offsetByCodePoints(0, Math.min(240, text.codePointCount(0, text.length())));
            return new Source(Long.toString(line.id()), line.senderName(), text.substring(0, length), line.createdAt());
        }).toList();
    }

    private static void checkNumbers(String text, List<Line> cited) {
        var numbers = new HashSet<String>();
        for (Line line : cited) {
            CLAIM.matcher(line.text()).results().forEach(match -> numbers.add(match.group()));
            CLAIM.matcher(DATE.format(line.createdAt())).results().forEach(match -> numbers.add(match.group()));
        }
        if (CLAIM.matcher(text).results().anyMatch(match -> !numbers.contains(match.group()))) throw invalid();
    }

    private List<Item> items(JsonNode node, String key, Set<Line> all) {
        var items = new ArrayList<Item>();
        for (var entry : array(node, key, 0, 12)) {
            String text = string(entry, "text", 500);
            var cited = citations(entry, 1);
            checkNumbers(text, cited);
            all.addAll(cited);
            String deadline = null;
            String assignee = null;
            if (key.equals("actionItems")) {
                if (entry.hasNonNull("deadline")) {
                    String exact = string(entry, "deadline", 80);
                    if (cited.stream().noneMatch(line -> line.text().contains(exact))) throw invalid();
                    deadline = exact;
                }
                if (entry.hasNonNull("assignee")) {
                    String actor = string(entry, "assignee", 12);
                    for (Line line : cited) {
                        if (messages.get(lines.indexOf(line)).get("from").equals(actor)
                                && TAKES_TASK.matcher(line.text()).find()) {
                            assignee = Long.toString(line.senderId());
                            break;
                        }
                    }
                    // Ambiguous third-party assignments are intentionally left unassigned.
                }
            }
            items.add(new Item(text, cited.stream().map(l -> Long.toString(l.id())).toList(), assignee, deadline));
        }
        return List.copyOf(items);
    }

    Summary summary(long chat, JsonNode node, boolean cached) {
        String overview = string(node, "overview", 1200);
        var cited = new LinkedHashSet<Line>();
        var points = items(node, "keyPoints", cited);
        var decisions = items(node, "decisions", cited);
        var actions = items(node, "actionItems", cited);
        var questions = items(node, "openQuestions", cited);
        var mentions = items(node, "mentions", cited);
        var topics = items(node, "topics", cited);
        if (cited.isEmpty()) throw invalid();
        checkNumbers(overview, List.copyOf(cited));
        return new Summary(Long.toString(chat), lines.size(), overview, points, decisions, actions, questions,
                mentions, topics, sources(cited), cached, "LLM", truncated);
    }

    Answer answer(JsonNode node, boolean cached) {
        var cited = citations(node, 0);
        if (cited.isEmpty()) {
            if (!node.path("answer").isString() || !node.path("answer").asString().isBlank()) throw invalid();
            return new Answer("", "NOT_FOUND", List.of(), cached);
        }
        String answer = string(node, "answer", 1800);
        checkNumbers(answer, cited);
        return new Answer(answer, cached ? "CACHE" : "LLM", sources(cited), cached);
    }
}
