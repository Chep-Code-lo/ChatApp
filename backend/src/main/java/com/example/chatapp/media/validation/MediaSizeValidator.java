package com.example.chatapp.media.validation;

import org.springframework.http.HttpStatus;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.media.entity.MediaFile;

public final class MediaSizeValidator {
    private static final long BYTES_PER_MB = 1024L * 1024;
    private MediaSizeValidator() {}
    public static void validateMaxSize(
            MediaFile.Kind kind,
            long sizeBytes) {

        int maxMb = switch (kind) {
            case IMAGE, VOICE -> 10;
            case FILE -> 25;
            case VIDEO -> 50;
        };
        if (sizeBytes > maxMb * BYTES_PER_MB) {
            throw new ApiException(
                    HttpStatus.CONTENT_TOO_LARGE,
                    "FILE_TOO_LARGE",
                    "Tệp không được vượt quá " + maxMb + " MB.");
        }
    }
}