package com.example.chatapp.chat;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A plain TEXT message on older clients. Only the numeric ID can be used for navigation. */
final class ContactCard {
    private static final Pattern CARD = Pattern.compile("QALL · ([^\\r\\n]{1,100})\\nqall://user/([1-9][0-9]{0,18})");
    private ContactCard() {}

    static String encode(long user, String name) {
        return "QALL · " + name.replaceAll("\\p{C}|\\R", " ").strip() + "\nqall://user/" + user;
    }

    static long user(String body) {
        if (body == null || body.length() > 256) return 0;
        Matcher match = CARD.matcher(body);
        if (!match.matches()) return 0;
        try { return Long.parseLong(match.group(2)); }
        catch (NumberFormatException invalid) { return 0; }
    }
}
