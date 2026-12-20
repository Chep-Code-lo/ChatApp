package com.example.chatapp.common.dto;

import com.example.chatapp.common.exception.ApiException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import org.springframework.http.HttpStatus;

/** Stable descending keyset for millisecond-precision event timestamps. */
public record ActivityCursor(LocalDateTime time, long id) {
    public static ActivityCursor parse(String value) {
        if (value == null) return new ActivityCursor(LocalDateTime.of(9999, 12, 31, 0, 0), Long.MAX_VALUE);
        try {
            String[] fields = value.split("_", -1);
            if (fields.length != 2) throw new IllegalArgumentException();
            long millis = Long.parseLong(fields[0]);
            long id = Long.parseLong(fields[1]);
            if (millis <= 0 || millis >= 253402300800000L || id <= 0) throw new IllegalArgumentException();
            return new ActivityCursor(LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneOffset.UTC), id);
        } catch (IllegalArgumentException error) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Cursor không hợp lệ.");
        }
    }

    public static String encode(Instant time, long id) {
        return time.toEpochMilli() + "_" + id;
    }
}
