package com.example.chatapp.ai.service;

import com.example.chatapp.common.exception.ApiException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

/** Data sent to the model uses opaque placeholders. Their values never leave this request. */
public final class AiText {
    private AiText() {}

    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?iuU)(?<![\\p{L}])(?:otp|pin|pass(?:word|code)?|pwd|mật\\s*(?:khẩu|mã)|mat khau|"
            + "mã\\s*(?:xác (?:thực|minh)|đăng nhập|bảo mật)|verification code|security code|"
            + "bearer|authorization|cookie|(?:access|refresh)[ _-]?token|token|api[ _-]?key|secret|"
            + "private key|recovery code|验证码|認証コード|인증번호|รหัสผ่าน)(?![\\p{L}])"
            + "|(?<![\\d/.-])(?!(?:19|20)\\d\\d(?:[-/]\\d|\\b))\\d{4,8}(?![\\d/.-]|\\s*(?:đ|vnd|usd|₫))|[a-zA-Z0-9_+/=-]{28,}|eyJ[\\w-]+\\.[\\w-]+\\.");
    private static final Pattern PROTECTED = Pattern.compile(
            "(?isuU)```.*?(?:```|$)|`[^`\\n]*`|(?:https?://|www\\.)\\S+|"
            + "[\\w.+-]+@[\\w.-]+|@[\\p{L}\\p{N}_.-]+|\\+?\\d+(?:[.,:/-]\\d+)*%?");
    private static final Pattern ADDED_FACT = Pattern.compile("(?iuU)\\d|@[\\p{L}\\p{N}_]|" + (char) 96);
    private static final Pattern MARKER = Pattern.compile("\\[\\[X\\d+]]");
    private static final Pattern UNSAFE = Pattern.compile("(?i)<\\s*/?\\s*(?:html|script|img|iframe|a\\b|style|svg|object)|"
            + "[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\u202a-\\u202e\\u2066-\\u2069]");
    private static final Pattern NEW_LINK = Pattern.compile("(?iuU)(?:https?://|www\\.|javascript:|intent:|data:text/)");
    private static final Pattern PRIVATE = Pattern.compile("(?iuU)(?:https?://|www\\.)\\S+|[\\w.+-]+@[\\w.-]+|"
            + "(?<!\\d)(?:\\+?\\d[ .()-]*){9,16}(?!\\d)|```[\\s\\S]*?(?:```|$)");

    public static boolean sensitive(String text) {
        return text == null || CREDENTIAL.matcher(text).find();
    }

    static String context(String text) {
        return sensitive(text) ? "" : PRIVATE.matcher(text).replaceAll("[private]").strip();
    }

    static String question(String text) {
        String safe = context(text);
        if (safe.isBlank()) throw privateText();
        return safe;
    }

    static Protected protect(String text) {
        if (sensitive(text) || MARKER.matcher(text).find()) throw privateText();
        var parts = new ArrayList<String>();
        String masked = PROTECTED.matcher(text).replaceAll(match -> {
            parts.add(match.group());
            return "[[X" + parts.size() + "]]";
        });
        return new Protected(masked, List.copyOf(parts));
    }

    record Protected(String masked, List<String> parts) {
        String restore(String result) {
            // The model never sees literal numbers, handles or code. Reject new ones too.
            if (ADDED_FACT.matcher(MARKER.matcher(result).replaceAll("")).find()) throw invalid();
            var matches = MARKER.matcher(result);
            var restored = new StringBuilder();
            int n = 0;
            while (matches.find()) {
                if (n >= parts.size() || !matches.group().equals("[[X" + (n + 1) + "]]")) throw invalid();
                matches.appendReplacement(restored, java.util.regex.Matcher.quoteReplacement(parts.get(n++)));
            }
            matches.appendTail(restored);
            if (n != parts.size() || restored.length() > 4000 || restored.toString().isBlank()) throw invalid();
            return restored.toString();
        }
        @Override public String toString() { return "[protected]"; }
    }

    static String string(JsonNode root, String field, int max) {
        return string(root.path(field), max);
    }

    static String string(JsonNode node, int max) {
        if (!node.isString()) throw invalid();
        String value = node.asString().strip();
        if (value.isEmpty() || value.length() > max || UNSAFE.matcher(value).find()
                || NEW_LINK.matcher(value).find()) throw invalid();
        return value;
    }

    static JsonNode array(JsonNode root, String field, int min, int max) {
        JsonNode array = root.path(field);
        if (!array.isArray() || array.size() < min || array.size() > max) throw invalid();
        return array;
    }

    static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_GATEWAY, "AI_INVALID_RESPONSE", "Kết quả AI không hợp lệ.");
    }

    static ApiException privateText() {
        return new ApiException(HttpStatus.BAD_REQUEST, "AI_SENSITIVE_CONTENT",
                "Hãy bỏ thông tin nhạy cảm trước khi dùng AI.");
    }

    static ApiException badInput() {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Dữ liệu yêu cầu không hợp lệ.");
    }

    static ApiException empty() {
        return new ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "AI_CONTEXT_EMPTY",
                "Không đủ nội dung được phép xử lý.");
    }

    static ApiException consent() {
        return new ApiException(HttpStatus.FORBIDDEN, "AI_CONSENT_REQUIRED", "Cần đồng ý xử lý nội dung trước khi dùng AI.");
    }
}
