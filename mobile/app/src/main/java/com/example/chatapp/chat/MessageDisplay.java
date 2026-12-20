package com.example.chatapp.chat;

import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.TemporalAccessor;
import java.time.temporal.TemporalQueries;
import java.util.List;
import java.util.Locale;

final class MessageDisplay {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT);

    private MessageDisplay() {}

    static String time(String timestamp, ZoneId deviceZone) {
        return formatTimestamp(timestamp, deviceZone, TIME);
    }

    static String day(String timestamp, ZoneId deviceZone) {
        return formatTimestamp(timestamp, deviceZone, DateTimeFormatter.ISO_LOCAL_DATE);
    }

    static String dateTime(String timestamp, ZoneId deviceZone) {
        return formatTimestamp(timestamp, deviceZone, DATE_TIME);
    }

    private static String formatTimestamp(String timestamp, ZoneId deviceZone, DateTimeFormatter format) {
        if (timestamp == null || timestamp.isBlank()) return "";
        try {
            TemporalAccessor parsed = DateTimeFormatter.ISO_DATE_TIME.parse(timestamp);
            ZoneOffset offset = parsed.query(TemporalQueries.offset());
            // DIRECT returns the same UTC database column without an offset. v2.3 sends an Instant.
            return LocalDateTime.from(parsed).toInstant(offset == null ? ZoneOffset.UTC : offset)
                    .atZone(deviceZone).format(format);
        } catch (DateTimeException invalid) {
            return "";
        }
    }

    static String media(String caption, String kindLabel, List<String> names, boolean preview) {
        if (preview && !caption.isBlank()) return caption;
        if (names.isEmpty()) return caption.isBlank() ? kindLabel : caption;
        String files = String.join(preview ? ", " : "\n", names);
        return caption.isBlank() || caption.equals(files) ? files : caption + "\n" + files;
    }

    static String voice(String label, Object durationMs) {
        if (!(durationMs instanceof Integer || durationMs instanceof Long)) return label;
        long ms = ((Number) durationMs).longValue();
        if (ms <= 0) return label;
        return label + " · " + (ms < 1000 ? "< " + duration(1000) : duration(ms));
    }

    static String callDuration(Object durationSeconds, boolean connected, boolean ended) {
        if (!connected || !ended || !(durationSeconds instanceof Integer || durationSeconds instanceof Long)) {
            return "";
        }
        long seconds = ((Number) durationSeconds).longValue();
        return seconds < 0 || seconds > Long.MAX_VALUE / 1000 ? "" : duration(seconds * 1000);
    }

    static String duration(long milliseconds) {
        long seconds = Math.max(0, milliseconds / 1000);
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }
}
