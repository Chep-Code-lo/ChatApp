package com.example.chatapp.media.validation;

import java.time.Duration;

import org.springframework.http.HttpStatus;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.media.entity.MediaFile;

public final class VoiceValidator {
    private static final Duration MAX_DURATION =
            Duration.ofMinutes(5);

    private VoiceValidator() {}
    public static void validateSize(long sizeBytes) {
        if (sizeBytes <= 0) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VALIDATION_ERROR",
                    "Bản ghi âm trống.");
        }
        MediaSizeValidator.validateMaxSize(
                MediaFile.Kind.VOICE,
                sizeBytes);
    }
    public static int resolveDurationMs(
            Duration measured,
            Long fallbackMs) {
        if (measured == null && fallbackMs == null) {
            throw invalidDuration();
        }
        Duration duration = measured != null
                ? measured
                : Duration.ofMillis(fallbackMs);

        if (duration.compareTo(MAX_DURATION) > 0) {
            throw new ApiException(
                    HttpStatus.BAD_REQUEST,
                    "VOICE_TOO_LONG",
                    "Bản ghi âm không được vượt quá 5 phút.");
        }

        if (duration.compareTo(Duration.ofMillis(1)) < 0) {
            throw invalidDuration();
        }

        return Math.toIntExact(duration.toMillis());
    }

    private static ApiException invalidDuration() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Thời lượng bản ghi âm không hợp lệ.");
    }
}