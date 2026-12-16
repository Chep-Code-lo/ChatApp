package com.example.chatapp.auth.entity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;

class OtpChallengeTest {

    private static final LocalDateTime START = LocalDateTime.of(2026, 1, 1, 12, 0);
    private static final String HASH = "a".repeat(64);
    private static final String NEXT = "b".repeat(64);

    private OtpChallenge challenge(OtpPurpose purpose) {
        return new OtpChallenge(1L, purpose, HASH, START, START.plusMinutes(5));
    }

    @Test
    void resendRotatesHashAtCooldownBoundaryAndPreservesAttempts() {
        var otp = challenge(OtpPurpose.REGISTER);
        otp.recordFailedAttempt(START);
        assertThrows(IllegalStateException.class, () -> otp.resend(NEXT, START.plusSeconds(59)));
        assertThrows(IllegalArgumentException.class, () -> otp.resend(HASH, START.plusMinutes(1)));
        otp.resend(NEXT, START.plusMinutes(1));
        assertEquals(NEXT, otp.getCodeHash());
        assertEquals(2, otp.getSendCount());
        assertEquals(1, otp.getAttempts());
        assertEquals(START.plusMinutes(6), otp.getExpiresAt());
    }

    @Test
    void locksAfterMoreThanFiveFailuresAndRejectsResend() {
        var otp = challenge(OtpPurpose.REGISTER);
        for (int i = 0; i < 5; i++) {
            otp.recordFailedAttempt(START);
        }
        assertEquals(OtpStatus.ACTIVE, otp.getStatus());
        otp.recordFailedAttempt(START);
        assertEquals(OtpStatus.LOCKED, otp.getStatus());
        assertThrows(IllegalStateException.class, () -> otp.resend(NEXT, START.plusMinutes(1)));
        assertThrows(IllegalStateException.class, () -> otp.consumeRegistration(START));
    }

    @Test
    void registrationCanOnlyBeConsumedOnce() {
        var otp = challenge(OtpPurpose.REGISTER);
        assertThrows(IllegalStateException.class, () -> otp.consumeForPasswordReset(NEXT, START));
        otp.consumeRegistration(START);
        assertEquals(OtpStatus.CONSUMED, otp.getStatus());
        assertEquals(START, otp.getConsumedAt());
        assertNull(otp.getResetTokenHash());
        assertThrows(IllegalStateException.class, () -> otp.consumeRegistration(START));
        assertThrows(IllegalStateException.class, () -> otp.resend(NEXT, START.plusMinutes(1)));
    }

    @Test
    void rejectsCodeAtExactExpiry() {
        var otp = challenge(OtpPurpose.REGISTER);
        assertThrows(IllegalStateException.class, () -> otp.consumeRegistration(otp.getExpiresAt()));
        assertNull(otp.getConsumedAt());
    }

    @Test
    void resetTokenIsSingleUseAndBoundToPurpose() {
        var otp = challenge(OtpPurpose.RESET_PASSWORD);
        assertThrows(IllegalStateException.class, () -> otp.consumeRegistration(START));
        assertThrows(IllegalArgumentException.class, () -> otp.consumeForPasswordReset("bad", START));
        otp.consumeForPasswordReset(NEXT, START);
        assertEquals(NEXT, otp.getResetTokenHash());
        assertEquals(START.plusMinutes(10), otp.getResetTokenExpiresAt());
        assertThrows(IllegalStateException.class, () -> otp.consumeForPasswordReset(HASH, START));
        otp.markResetTokenUsed(START.plusMinutes(9));
        assertThrows(IllegalStateException.class, () -> otp.markResetTokenUsed(START.plusMinutes(9)));
    }

    @Test
    void rejectsResetTokenAtExactExpiry() {
        var otp = challenge(OtpPurpose.RESET_PASSWORD);
        otp.consumeForPasswordReset(NEXT, START);
        assertThrows(IllegalStateException.class, () -> otp.markResetTokenUsed(START.plusMinutes(10)));
        assertNull(otp.getResetTokenUsedAt());
    }
}
