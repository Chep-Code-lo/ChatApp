package com.example.chatapp.auth.service;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;

class TotpCodeTest {
    // Official RFC 6238 / RFC 4226 test secret: ASCII "12345678901234567890"
    private static final String RFC_SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ";

    @Test
    void matchesRfc6238Sha1Vectors() {
        assertEquals("287082", TotpCode.codeAt(RFC_SECRET, 59L / 30L));
        assertEquals("081804", TotpCode.codeAt(RFC_SECRET, 1111111109L / 30L));
        assertEquals("050471", TotpCode.codeAt(RFC_SECRET, 1111111111L / 30L));
        assertEquals("005924", TotpCode.codeAt(RFC_SECRET, 1234567890L / 30L));
    }

    @Test
    void verifiesWithinWindowAndPreventsReplay() {
        long epoch = 1_700_000_010L;
        long step = epoch / 30L;
        String code = TotpCode.codeAt(RFC_SECRET, step);
        var verified = TotpCode.verifyStep(RFC_SECRET, code, epoch, null);
        assertTrue(verified.isPresent());
        assertEquals(step, verified.getAsLong());
        assertTrue(TotpCode.verifyStep(RFC_SECRET, code, epoch, step).isEmpty());
        assertTrue(TotpCode.verifyStep(RFC_SECRET, "abcdef", epoch, null).isEmpty());
    }

    @Test
    void generatesValidBase32SecretAndOtpAuthUri() {
        String secret = TotpCode.generateSecret();
        assertEquals(32, secret.length());
        assertTrue(secret.matches("[A-Z2-7]{32}"));
        String uri = TotpCode.otpauthUri("QALL", "+84901234567", secret);
        assertTrue(uri.startsWith("otpauth://totp/QALL:%2B84901234567?secret=" + secret));
        assertTrue(uri.contains("issuer=QALL"));
    }
}
