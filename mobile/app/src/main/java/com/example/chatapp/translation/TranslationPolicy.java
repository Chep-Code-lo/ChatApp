package com.example.chatapp.translation;

import java.util.Locale;
import java.util.regex.Pattern;

/** Conservative on-device hints. Never send a message out merely to identify its language. */
public final class TranslationPolicy {
    private TranslationPolicy() {}
    private static final Pattern VI = Pattern.compile("[ăđơưạ-ỹ]|\\b(xin chào|cảm ơn|mình|không|bạn)\\b");
    private static final Pattern EN = Pattern.compile("\\b(hello|please|thanks|tomorrow|today|your|where|could|would|meeting)\\b");
    private static final Pattern FR = Pattern.compile("\\b(bonjour|merci|comment|demain|vous|salut)\\b");

    public static boolean suggest(String message, String target) {
        String text = message.substring(0, Math.min(384, message.length())).toLowerCase(Locale.ROOT);
        if (text.length() < 3 || text.contains("://") || text.contains("```")) return false;
        String source;
        if (text.codePoints().anyMatch(c -> c >= 0x3040 && c <= 0x30ff)) source = "ja";
        else if (text.codePoints().anyMatch(c -> c >= 0xac00 && c <= 0xd7af)) source = "ko";
        else if (text.codePoints().anyMatch(c -> c >= 0xe00 && c <= 0xe7f)) source = "th";
        else if (text.codePoints().anyMatch(c -> c >= 0x4e00 && c <= 0x9fff)) source = "zh";
        else if (VI.matcher(text).find()) source = "vi";
        else if (FR.matcher(text).find()) source = "fr";
        else if (EN.matcher(text).find()) source = "en";
        else return false;
        return !target.startsWith(source);
    }
}
