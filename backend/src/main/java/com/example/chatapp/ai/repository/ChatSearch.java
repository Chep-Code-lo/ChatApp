package com.example.chatapp.ai.repository;

import com.example.chatapp.ai.repository.AiContextRepository.Line;
import java.text.Normalizer;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Bilingual lexical retrieval. Scores are only used for ordering, not confidence. */
record ChatSearch(List<String> terms, Instant day, boolean personal, String phrase) {
    private static final ZoneId LOCAL = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");
    private static final Pattern SEPARATORS = Pattern.compile("[^\\p{L}\\p{N}]+");
    private static final Pattern PERSON = Pattern.compile("\\b(toi|minh|cua em|my|me|i)\\b");
    private static final Set<String> TASKS = Set.of("giao", "viec", "cong", "task", "tasks");
    private static final Pattern TIME = Pattern.compile("\\b(hom qua|hom nay|yesterday|today)\\b");
    private static final Set<String> IGNORE = Set.of(("ai la nao gi khi nhung cua cho toi minh va co duoc da ve "
            + "trong vao ngay tim lai tin nhan noi den cac the mot chua khong luc do an nhom "
            + "who where what when which was is are by how did to a about this my me i from for of on in "
            + "find show messages message please that with has sent gui").split(" "));

    static ChatSearch parse(String question, Instant now) {
        String text = fold(question);
        var time = TIME.matcher(text);
        Instant day = null;
        if (time.find()) {
            int ago = time.group().equals("hom qua") || time.group().equals("yesterday") ? 1 : 0;
            day = now.atZone(LOCAL).toLocalDate().minusDays(ago).atStartOfDay(LOCAL).toInstant();
        }
        boolean personal = PERSON.matcher(text).find();
        String normalized = synonyms(TIME.matcher(text).replaceAll(" "));
        List<String> terms = Arrays.stream(normalized.split(" +"))
                .filter(s -> s.length() >= 2 && !IGNORE.contains(s)).distinct().limit(12).toList();
        return new ChatSearch(terms, day, personal, String.join(" ", terms));
    }

    private static String synonyms(String text) {
        return text.replace("thoi han", "deadline").replace("han nop", "deadline")
                .replace("due date", "deadline").replace("dang nhap", "login")
                .replace("sign in", "login").replace("log in", "login")
                .replace("quyet dinh", "chot").replace("thong nhat", "chot").replace("decided", "chot")
                .replace("duong dan", "link").replace("https ", "link ").replace("http ", "link ")
                .replace("phu trach", "owner").replace("responsible", "owner");
    }

    private static String fold(String value) {
        String plain = MARKS.matcher(Normalizer.normalize(value.toLowerCase(Locale.ROOT), Normalizer.Form.NFD))
                .replaceAll("").replace('đ', 'd');
        return SEPARATORS.matcher(plain).replaceAll(" ").strip();
    }

    private record Hit(Line row, int score, String content) {}

    String fullText() {
        StringBuilder query = new StringBuilder(phrase);
        for (String term : terms) {
            query.append(switch (term) {
                case "deadline" -> " hạn nộp thời hạn due date";
                case "login" -> " đăng nhập sign in";
                case "owner" -> " phụ trách responsible";
                case "chot" -> " quyết định thống nhất decided";
                case "link" -> " đường dẫn https";
                default -> "";
            });
        }
        return query.toString();
    }

    List<Line> rank(List<Line> candidates) {
        Set<String> seen = new HashSet<>();
        return candidates.stream().map(this::score).filter(hit -> hit.score() > 0)
                .sorted(Comparator.comparingInt(Hit::score).reversed()
                        .thenComparing(hit -> hit.row().id(), Comparator.reverseOrder()))
                .filter(hit -> seen.add(hit.content())).map(Hit::row).toList();
    }

    private Hit score(Line row) {
        String content = fold(row.text());
        String text = " " + synonyms(content) + " ";
        String sender = " " + fold(row.senderName()) + " ";
        int score = terms.isEmpty() || (personal && TASKS.containsAll(terms)) ? 1 : 0;
        int hits = 0;
        for (String term : terms) {
            String word = " " + term + " ";
            if (text.contains(word)) {
                score += 4;
                hits++;
            } else if (sender.contains(word)) {
                score += 2;
                hits++;
            }
        }
        if (!terms.isEmpty() && text.contains(" " + phrase + " ")) score += 6;
        if (terms.size() >= 3 && hits < 2 && !personal) score = 0;
        return new Hit(row, score, content);
    }
}
