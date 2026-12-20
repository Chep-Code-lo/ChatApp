package com.example.chatapp.chat;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** A plain TEXT message on older clients. Only the numeric ID can be used for navigation. */
final class ContactCard {
    private static final Pattern CARD = Pattern.compile("QALL · ([^\\r\\n]{1,100})\\nqall://user/([1-9][0-9]{0,18})");
    final long id;
    final String name;

    private ContactCard(long id, String name) {
        this.id = id;
        this.name = name;
    }

    static String encode(long user, String name) {
        return "QALL · " + name.replaceAll("\\p{C}|\\R", " ").strip() + "\nqall://user/" + user;
    }

    static long user(String body) {
        ContactCard card = parse(body);
        return card == null ? 0 : card.id;
    }

    static ContactCard parse(String body) {
        if (body == null || body.length() > 256 || !body.startsWith("QALL · ")) return null;
        Matcher match = CARD.matcher(body);
        if (!match.matches() || match.group(1).isBlank()) return null;
        try { return new ContactCard(Long.parseLong(match.group(2)), match.group(1).strip()); }
        catch (NumberFormatException invalid) { return null; }
    }
}
