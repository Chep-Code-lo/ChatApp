package com.example.chatapp.auth.password;

import static org.junit.Assert.*;
import org.junit.Test;

public class OtpChallengeTest {
    private static final String ID = "12345678-1234-1234-1234-123456789abc";

    @Test public void sixAsciiDigitsIncludingLeadingZero() {
        assertTrue(OtpChallenge.validCode("012345"));
        for (String s : new String[]{null, "", "12345", "1234567", "１２３４５６", "12345a", " 123456"}) {
            assertFalse(OtpChallenge.validCode(s));
        }
    }

    @Test public void requiresCanonicalIdAndSupportedPurpose() {
        for (String id : new String[]{null, "", "1-2-3-4-5", ID + "0"}) {
            assertThrows(IllegalArgumentException.class, () -> OtpChallenge.issued(id, "REGISTER", 0));
        }
        assertThrows(IllegalArgumentException.class, () -> OtpChallenge.issued(ID, "LOGIN", 0));
    }

    @Test public void registrationUsesServerDeadlines() {
        OtpChallenge c = OtpChallenge.registered(ID, 90000, 1000, 12);
        assertEquals(OtpChallenge.Purpose.REGISTER, c.purpose);
        assertEquals(12, c.secondsLeft(1001));
        assertEquals(1, c.secondsLeft(12999));
        assertEquals(0, c.secondsLeft(13000));
        assertFalse(c.expired(89999));
        assertTrue(c.expired(90000));
    }

    @Test public void recreationDoesNotRestartCooldown() {
        OtpChallenge c = OtpChallenge.issued(ID, "RESET_PASSWORD", 2000);
        OtpChallenge restored = new OtpChallenge(c.id, c.purpose.name(), c.expiresAt, c.resendAt);
        assertEquals(20, restored.secondsLeft(42000));
        assertTrue(restored.expired(302000));
    }

    @Test public void rateLimitNeverShortensCurrentWaitOrExtendsExpiry() {
        OtpChallenge c = OtpChallenge.issued(ID, "REGISTER", 0);
        assertEquals(50, c.rateLimited(10000, 2).secondsLeft(10000));
        OtpChallenge limited = c.rateLimited(10000, 90);
        assertEquals(90, limited.secondsLeft(10000));
        assertEquals(c.expiresAt, limited.expiresAt);
    }

    @Test public void successfulResendKeepsIdentityAndRenewsDeadlines() {
        OtpChallenge c = OtpChallenge.issued(ID, "RESET_PASSWORD", 0).afterResend(70000);
        assertEquals(ID, c.id);
        assertEquals(OtpChallenge.Purpose.RESET_PASSWORD, c.purpose);
        assertEquals(60, c.secondsLeft(70000));
        assertEquals(370000, c.expiresAt);
    }
}
