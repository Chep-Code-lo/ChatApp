package com.example.chatapp.auth.service;

import java.net.URLEncoder;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Locale;
import java.util.OptionalLong;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/** RFC 6238 / RFC 4226 TOTP generator and verifier (HMAC-SHA1, 6 digits, 30s period). */
public final class TotpCode {
    public static final int DIGITS = 6;
    public static final long PERIOD_SECONDS = 30L;
    private static final int SECRET_BYTES = 20;
    private static final int WINDOW = 1;
    private static final char[] BASE32 = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".toCharArray();
    private static final SecureRandom RANDOM = new SecureRandom();

    private TotpCode() {
    }

    public static String generateSecret() {
        byte[] bytes = new byte[SECRET_BYTES];
        RANDOM.nextBytes(bytes);
        return encodeBase32(bytes);
    }

    public static String otpauthUri(String issuer, String accountName, String secret) {
        String encodedIssuer = encodeUriPart(issuer);
        String encodedAccount = encodeUriPart(accountName);
        return "otpauth://totp/" + encodedIssuer + ":" + encodedAccount
                + "?secret=" + secret
                + "&issuer=" + encodedIssuer
                + "&algorithm=SHA1&digits=" + DIGITS
                + "&period=" + PERIOD_SECONDS;
    }

    public static OptionalLong verifyStep(String base32Secret, String code, long epochSeconds, Long lastUsedStep) {
        if (code == null || !code.matches("[0-9]{6}")) {
            return OptionalLong.empty();
        }
        byte[] key = decodeBase32(base32Secret);
        byte[] candidate = code.getBytes(StandardCharsets.US_ASCII);
        long currentStep = Math.floorDiv(epochSeconds, PERIOD_SECONDS);
        long matched = Long.MIN_VALUE;
        for (long delta = -WINDOW; delta <= WINDOW; delta++) {
            long step = currentStep + delta;
            if (step < 0) {
                continue;
            }
            byte[] expected = codeForKey(key, step).getBytes(StandardCharsets.US_ASCII);
            if (MessageDigest.isEqual(expected, candidate)) {
                matched = step;
            }
        }
        if (matched == Long.MIN_VALUE) {
            return OptionalLong.empty();
        }
        if (lastUsedStep != null && matched <= lastUsedStep) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(matched);
    }

    public static String codeAt(String base32Secret, long timeStep) {
        return codeForKey(decodeBase32(base32Secret), timeStep);
    }

    private static String codeForKey(byte[] key, long timeStep) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(key, "HmacSHA1"));
            byte[] hash = mac.doFinal(ByteBuffer.allocate(8).putLong(timeStep).array());
            int offset = hash[hash.length - 1] & 0x0F;
            int binary = ((hash[offset] & 0x7F) << 24)
                    | ((hash[offset + 1] & 0xFF) << 16)
                    | ((hash[offset + 2] & 0xFF) << 8)
                    | (hash[offset + 3] & 0xFF);
            int otp = binary % 1_000_000;
            return String.format(Locale.ROOT, "%06d", otp);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("HMAC-SHA1 unavailable", ex);
        }
    }

    static String encodeBase32(byte[] data) {
        StringBuilder out = new StringBuilder((data.length * 8 + 4) / 5);
        int buffer = 0;
        int bitsLeft = 0;
        for (byte b : data) {
            buffer = (buffer << 8) | (b & 0xFF);
            bitsLeft += 8;
            while (bitsLeft >= 5) {
                bitsLeft -= 5;
                out.append(BASE32[(buffer >>> bitsLeft) & 0x1F]);
            }
        }
        if (bitsLeft > 0) {
            out.append(BASE32[(buffer << (5 - bitsLeft)) & 0x1F]);
        }
        return out.toString();
    }

    static byte[] decodeBase32(String input) {
        String normalized = input.replace("=", "").replace(" ", "").toUpperCase(Locale.ROOT);
        byte[] out = new byte[(normalized.length() * 5) / 8];
        int buffer = 0;
        int bitsLeft = 0;
        int index = 0;
        for (int i = 0; i < normalized.length(); i++) {
            char c = normalized.charAt(i);
            int value;
            if (c >= 'A' && c <= 'Z') {
                value = c - 'A';
            } else if (c >= '2' && c <= '7') {
                value = 26 + (c - '2');
            } else {
                throw new IllegalArgumentException("Invalid Base32 character");
            }
            buffer = (buffer << 5) | value;
            bitsLeft += 5;
            if (bitsLeft >= 8) {
                bitsLeft -= 8;
                out[index++] = (byte) ((buffer >>> bitsLeft) & 0xFF);
            }
        }
        return out;
    }

    private static String encodeUriPart(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20");
    }
}
