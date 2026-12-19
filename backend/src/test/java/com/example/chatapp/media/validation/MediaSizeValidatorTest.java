package com.example.chatapp.media.validation;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.media.entity.MediaFile;

class MediaSizeValidatorTest {
    @ParameterizedTest
    @CsvSource({
            "IMAGE, 10",
            "VIDEO, 50",
            "FILE, 25",
            "VOICE, 10"
    })
    void acceptsLimitAndRejectsOneByteOver(
            MediaFile.Kind kind,
            long maxMb) {
        long limit = maxMb * 1024 * 1024;
        assertDoesNotThrow(
                () -> MediaSizeValidator.validateMaxSize(kind, limit));
        var error = assertThrows(
                ApiException.class,
                () -> MediaSizeValidator.validateMaxSize(kind, limit + 1));
        assertEquals(413, error.getStatus().value());
        assertEquals("FILE_TOO_LARGE", error.getCode());
    }
}