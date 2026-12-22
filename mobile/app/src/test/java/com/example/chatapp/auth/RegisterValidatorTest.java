package com.example.chatapp.auth;

import static org.junit.Assert.*;
import org.junit.Test;

public class RegisterValidatorTest {
    @Test public void displayNameUsesDtoLimit() {
        assertTrue(AuthValidator.validName("Đ"));
        assertTrue(AuthValidator.validName("a".repeat(50)));
        assertTrue(AuthValidator.validName("a".repeat(51)));
        assertTrue(AuthValidator.validName("🌱".repeat(100)));
        assertFalse(AuthValidator.validName("🌱".repeat(101)));
        assertFalse(AuthValidator.validName("a".repeat(101)));
        assertFalse(AuthValidator.validName("  "));
    }

    @Test public void emailSyntaxAndAscii() {
        assertTrue(AuthValidator.validEmail("an+qall@example.com"));
        for (String value : new String[]{"", "a@", "@example.com", "a@@example.com",
                "a..b@example.com", "an@-example.com", "tên@example.com", "a b@example.com"}) {
            assertFalse(value, AuthValidator.validEmail(value));
        }
    }

    @Test public void emailLength() {
        String address = "a".repeat(64) + "@" + ("b".repeat(62) + ".").repeat(2) + "c".repeat(63);
        assertTrue(AuthValidator.validEmail(address));
        assertFalse(AuthValidator.validEmail(address.replaceFirst("b", "bb")));
        assertFalse(AuthValidator.validEmail("a".repeat(65) + "@example.com"));
    }

    @Test public void requiresLetterAndDigit() {
        assertFalse(AuthValidator.validPassword("abcdefgh"));
        assertFalse(AuthValidator.validPassword("12345678"));
        assertFalse(AuthValidator.validPassword("abc1234"));
        assertTrue(AuthValidator.validPassword("abc12345"));
    }

    @Test public void countsUnicodeCodePoints() {
        assertFalse(AuthValidator.validPassword("a1" + "😀".repeat(5)));
        assertTrue(AuthValidator.validPassword("Đ1" + "😀".repeat(62)));
        assertFalse(AuthValidator.validPassword("Đ1" + "😀".repeat(63)));
    }

    @Test public void confirmationIsExact() {
        assertTrue(AuthValidator.matches(" abc1234", new StringBuilder(" abc1234")));
        assertFalse(AuthValidator.matches(" abc1234", "abc1234"));
        assertFalse(AuthValidator.matches("abc12345", "Abc12345"));
        assertFalse(AuthValidator.matches("", ""));
    }
}
