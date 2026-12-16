package com.example.chatapp.auth.validation;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

import com.example.chatapp.common.exception.ApiException;

class PasswordPolicyTest {

    @ParameterizedTest(name = "Mật khẩu hợp lệ - trường hợp {index}")
    @ValueSource(strings = {
            "Abc12345",
            "abcdefgh1",
            "1234567a",
            "ABCDEFG1",
            "MậtKhẩu123",
            "abc 1234",
            "Test@123",
            "A1!!!!!!"
    })
    void shouldAcceptValidPassword(String password) {
        assertDoesNotThrow(() -> PasswordPolicy.validate(password));
    }

    @ParameterizedTest(name = "Mật khẩu không hợp lệ - trường hợp {index}")
    @NullAndEmptySource
    @ValueSource(strings = {
            "Abc1234",
            "abcdefgh",
            "ABCDEFGH",
            "12345678",
            "!!!!!!!!",
            "        ",
            "abc@#$%^",
            "1234!@#$"
    })
    void shouldRejectInvalidPassword(String password) {
        assertWeakPassword(password);
    }

    @Test
    void shouldAcceptPasswordWithExactlyEightCharacters() {
        String password = "a".repeat(7) + "1";

        assertDoesNotThrow(() -> PasswordPolicy.validate(password));
    }

    @Test
    void shouldRejectPasswordWithSevenCharacters() {
        String password = "a".repeat(6) + "1";

        assertWeakPassword(password);
    }

    @Test
    void shouldAcceptPasswordWithExactlySixtyFourCharacters() {
        String password = "a".repeat(63) + "1";

        assertDoesNotThrow(() -> PasswordPolicy.validate(password));
    }

    @Test
    void shouldRejectPasswordWithSixtyFiveCharacters() {
        String password = "a".repeat(64) + "1";

        assertWeakPassword(password);
    }

    @Test
    void shouldCountUnicodeCodePointsCorrectly() {
        String password = "a1" + "😀".repeat(62);

        assertDoesNotThrow(() -> PasswordPolicy.validate(password));
    }

    @Test
    void shouldRejectUnicodePasswordExceedingMaximumLength() {
        String password = "a1" + "😀".repeat(63);

        assertWeakPassword(password);
    }

    @Test
    void shouldRejectUnicodePasswordBelowMinimumLength() {
        String password = "a1" + "😀".repeat(5);

        assertWeakPassword(password);
    }

    private static void assertWeakPassword(String password) {
        ApiException exception = assertThrows(
                ApiException.class,
                () -> PasswordPolicy.validate(password)
        );

        assertEquals(HttpStatus.BAD_REQUEST, exception.getStatus());
        assertEquals("WEAK_PASSWORD", exception.getCode());
    }
}