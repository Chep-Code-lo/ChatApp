package com.example.chatapp.media.validation;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.time.Duration;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import com.example.chatapp.common.exception.ApiException;

class VoiceValidatorTest {

    @Test
    void checksVoiceSizeLimits() {
        long max = 10L * 1024 * 1024;

        assertDoesNotThrow(
                () -> VoiceValidator.validateSize(max));

        assertError(
                413,
                "FILE_TOO_LARGE",
                () -> VoiceValidator.validateSize(max + 1));

        assertError(
                400,
                "VALIDATION_ERROR",
                () -> VoiceValidator.validateSize(0));
    }

    @Test
    void prefersFileDurationAndAllowsMissingClientValue() {
        assertEquals(
                300_000,
                VoiceValidator.resolveDurationMs(
                        Duration.ofMinutes(5),
                        null));

        assertEquals(
                2_000,
                VoiceValidator.resolveDurationMs(
                        Duration.ofSeconds(2),
                        1L));
    }

    @Test
    void rejectsExcessBeforeRoundingToMillis() {
        var over = Duration.ofMinutes(5).plusNanos(1);

        assertError(
                400,
                "VOICE_TOO_LONG",
                () -> VoiceValidator.resolveDurationMs(over, 1L));
    }

    @Test
    void validatesFallbackOnlyWhenMeasurementIsAbsent() {
        assertEquals(
                1_234,
                VoiceValidator.resolveDurationMs(null, 1_234L));

        assertError(
                400,
                "VOICE_TOO_LONG",
                () -> VoiceValidator.resolveDurationMs(
                        null,
                        300_001L));

        assertError(
                400,
                "VALIDATION_ERROR",
                () -> VoiceValidator.resolveDurationMs(
                        null,
                        null));

        assertError(
                400,
                "VALIDATION_ERROR",
                () -> VoiceValidator.resolveDurationMs(
                        null,
                        -1L));

        assertError(
                400,
                "VALIDATION_ERROR",
                () -> VoiceValidator.resolveDurationMs(
                        Duration.ZERO,
                        1L));
    }

    private static void assertError(
            int status,
            String code,
            Executable action) {

        var error = assertThrows(
                ApiException.class,
                action);

        assertEquals(status, error.getStatus().value());
        assertEquals(code, error.getCode());
    }
}