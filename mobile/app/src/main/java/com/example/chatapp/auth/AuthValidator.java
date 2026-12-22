package com.example.chatapp.auth;

import java.util.regex.Pattern;

public final class AuthValidator {
    private static final Pattern PHONE = Pattern.compile("[+]?[0-9() .-]+");

    private AuthValidator() {}

    // The server validates national numbering plans and normalizes to E.164.
    public static boolean hasPhoneSyntax(String input) {
        if (input == null || input.length() > 250) return false;
        String value = input.strip();
        if (!PHONE.matcher(value).matches()) return false;
        int digits = 0;
        boolean nonZero = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c >= '0' && c <= '9') {
                digits++;
                if (c != '0') nonZero = true;
            }
        }
        return nonZero && digits >= 4 && (!value.startsWith("+") || digits <= 15);
    }

    public static boolean hasPassword(CharSequence value) {
        if (value == null) return false;
        for (int i = 0; i < value.length(); i++) {
            if (!Character.isWhitespace(value.charAt(i))) return true;
        }
        return false;
    }

    private static final Pattern LOCAL = Pattern.compile("[A-Za-z0-9!#$%&'*+/=?^_{|}~.\u0060-]+");
    private static final Pattern LABEL = Pattern.compile("[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?");

    public static boolean validName(String name) {
        return name != null && !name.isBlank() && name.codePointCount(0, name.length()) <= 100;
    }

    // Preliminary check for common ASCII addresses. The server verifies delivery by OTP.
    public static boolean validEmail(String email) {
        if (email == null || email.length() > 254) return false;
        int at = email.indexOf('@');
        if (at < 1 || at > 64) return false;
        String local = email.substring(0, at);
        if (!LOCAL.matcher(local).matches() || local.startsWith(".")
                || local.endsWith(".") || local.contains("..")) return false;
        String[] labels = email.substring(at + 1).split("\\.", -1);
        for (String label : labels) {
            if (!LABEL.matcher(label).matches()) return false;
        }
        return true;
    }

    public static boolean validPassword(CharSequence password) {
        if (password == null) return false;
        int count = 0;
        boolean letter = false;
        boolean digit = false;
        for (int i = 0; i < password.length(); ) {
            int cp = Character.codePointAt(password, i);
            i += Character.charCount(cp);
            if (++count > 64) return false;
            letter |= Character.isLetter(cp);
            digit |= Character.isDigit(cp);
        }
        return count >= 8 && letter && digit;
    }

    public static boolean matches(CharSequence password, CharSequence confirmation) {
        if (password == null || confirmation == null || password.length() == 0
                || password.length() != confirmation.length()) return false;
        for (int i = 0; i < password.length(); i++) {
            if (password.charAt(i) != confirmation.charAt(i)) return false;
        }
        return true;
    }
}
