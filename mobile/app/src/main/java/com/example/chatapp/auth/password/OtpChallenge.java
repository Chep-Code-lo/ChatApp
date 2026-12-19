package com.example.chatapp.auth.password;

import java.util.regex.Pattern;

public final class OtpChallenge {
    enum Purpose { REGISTER, RESET_PASSWORD }

    private static final Pattern ID = Pattern.compile(
            "[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}");
    private static final Pattern CODE = Pattern.compile("[0-9]{6}");
    final String id;
    final Purpose purpose;
    final long expiresAt;
    final long resendAt;

    OtpChallenge(String id, String purpose, long expiresAt, long resendAt) {
        if (id == null || !ID.matcher(id).matches() || purpose == null
                || expiresAt <= 0 || resendAt < 0) throw new IllegalArgumentException();
        this.id = id;
        this.purpose = Purpose.valueOf(purpose);
        this.expiresAt = expiresAt;
        this.resendAt = resendAt;
    }

    public static boolean validCode(CharSequence code) {
        return code != null && CODE.matcher(code).matches();
    }

    static OtpChallenge registered(String id, long expiresAt, long now, int resendAfterSeconds) {
        if (resendAfterSeconds < 0) throw new IllegalArgumentException();
        return new OtpChallenge(id, Purpose.REGISTER.name(), expiresAt, now + resendAfterSeconds * 1000L);
    }

    // Forgot and successful resend (204) have no expiry/cooldown fields.
    static OtpChallenge issued(String id, String purpose, long now) {
        return new OtpChallenge(id, purpose, now + 300_000L, now + 60_000L);
    }

    OtpChallenge afterResend(long now) {
        return issued(id, purpose.name(), now);
    }

    OtpChallenge rateLimited(long now, int retryAfterSeconds) {
        if (retryAfterSeconds < 0) throw new IllegalArgumentException();
        return new OtpChallenge(id, purpose.name(), expiresAt,
                Math.max(resendAt, now + retryAfterSeconds * 1000L));
    }

    boolean expired(long now) {
        return now >= expiresAt;
    }

    long secondsLeft(long now) {
        return now >= resendAt ? 0 : 1 + (resendAt - now - 1) / 1000;
    }
}
