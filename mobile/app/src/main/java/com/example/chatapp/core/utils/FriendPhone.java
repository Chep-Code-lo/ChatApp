package com.example.chatapp.core.utils;

import java.util.regex.Pattern;

/** Full local or international number accepted by the contact directory. */
public final class FriendPhone {
    private static final Pattern SEPARATORS = Pattern.compile("[ ().-]");
    private static final Pattern NUMBER = Pattern.compile("0[1-9][0-9]{8,9}|[+][1-9][0-9]{7,14}");

    private FriendPhone() {}

    public static boolean isComplete(String text) {
        return text != null && text.length() <= 100
                && NUMBER.matcher(SEPARATORS.matcher(text).replaceAll("")).matches();
    }
}
