package com.example.chatapp.auth;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class LoginValidatorTest {
    @Test public void acceptsFormattedPhoneNumbers() {
        for (String value : new String[]{"0901234567", " 090 123 4567 ", "+84901234567",
                "+84 901-234-567", "+1 (202) 555-0123"}) {
            assertTrue(value, AuthValidator.hasPhoneSyntax(value));
        }
    }

    @Test public void rejectsInvalidSyntax() {
        for (String value : new String[]{null, "", "  ", "123", "0000000000", "an@example.com",
                "++84901234567", "0901234567\n123", "+84901234567890123456789",
                "0901234567 ext 123", "9".repeat(251)}) {
            assertFalse(value, AuthValidator.hasPhoneSyntax(value));
        }
    }

    @Test public void rejectsBlankPasswords() {
        assertFalse(AuthValidator.hasPassword(null));
        assertFalse(AuthValidator.hasPassword(""));
        assertFalse(AuthValidator.hasPassword(" \t "));
    }

    @Test public void doesNotApplyRegistrationPolicyAtLogin() {
        assertTrue(AuthValidator.hasPassword("x"));
        assertTrue(AuthValidator.hasPassword(" pass word "));
    }
}
