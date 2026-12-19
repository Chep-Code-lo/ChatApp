package com.example.chatapp.auth.password;

/** Single in-memory recovery flow. All times use elapsedRealtime milliseconds. */
final class ResetGrant {
    static final long TTL = 600_000L;
    private String challengeId;
    private String token;
    private long deadline;

    synchronized void issue(OtpChallenge challenge, String value, long now) {
        clear();
        if (challenge.purpose != OtpChallenge.Purpose.RESET_PASSWORD
                || value == null || value.isBlank()) throw new IllegalArgumentException();
        challengeId = challenge.id;
        token = value;
        deadline = now + TTL;
    }

    synchronized long remaining(String id, long now) {
        if (now >= deadline) clear();
        return token != null && challengeId.equals(id) ? deadline - now : 0;
    }

    // Call only when dispatching the reset request. Never retry an uncertain result.
    synchronized String take(String id, long now) {
        if (remaining(id, now) == 0) return null;
        String result = token;
        clear();
        return result;
    }

    synchronized void discard(String id) {
        if (challengeId != null && challengeId.equals(id)) clear();
    }

    private void clear() {
        token = null;
        challengeId = null;
        deadline = 0;
    }
}
