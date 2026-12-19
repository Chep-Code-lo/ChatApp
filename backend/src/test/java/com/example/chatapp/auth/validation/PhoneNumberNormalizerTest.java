package com.example.chatapp.auth.validation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;

import com.example.chatapp.common.exception.ApiException;

class PhoneNumberNormalizerTest {

    @ParameterizedTest
    @CsvSource({
            "0901234567, +84901234567",
            "+84901234567, +84901234567",
            "' 090 123 4567 ', +84901234567",
            "+84 901-234-567, +84901234567",
            "+1 202-555-0123, +12025550123"
    })
    void normalizesToE164(String input, String expected) {
        String normalized = PhoneNumberNormalizer.normalize(input);
        assertEquals(expected, normalized);
        assertEquals(normalized, PhoneNumberNormalizer.normalize(normalized));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
            "   ", "123", "0000000000", "+999123456789",
            "an@example.com", "0901234567@example.com", "tel:0901234567",
            "0901234567 ext 123", "++84901234567", "0901234567\n123",
            "+84901234567890123456789"
    })
    void rejectsInvalidInput(String input) {
        ApiException error = assertThrows(ApiException.class,
                () -> PhoneNumberNormalizer.normalize(input));
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatus());
        assertEquals("VALIDATION_ERROR", error.getCode());
    }
}
