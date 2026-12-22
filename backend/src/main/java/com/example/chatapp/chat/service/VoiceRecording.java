package com.example.chatapp.chat.service;

import com.example.chatapp.common.exception.ApiException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import org.springframework.http.HttpStatus;

/** Legacy DIRECT M4A limits only. Shared upload validation belongs to Media. */
@Deprecated
final class VoiceRecording {
    static final long MAX_BYTES = 5 * 1024 * 1024;
    private static final long MAX_DURATION = 300_000;

    private VoiceRecording() {}

    static int durationMs(byte[] bytes) {
        ByteBuffer data = ByteBuffer.wrap(bytes);
        Map<String, ByteBuffer> file = boxes(data);
        ByteBuffer brand = required(file, "ftyp");
        ByteBuffer media = required(file, "mdat");
        if (brand.remaining() < 8 || !media.hasRemaining()) {
            throw invalid();
        }
        // The client records one AAC audio track in a non-fragmented MPEG-4 container.
        var track = boxes(required(boxes(required(file, "moov")), "trak"));
        var metadata = boxes(required(track, "mdia"));
        ByteBuffer handler = required(metadata, "hdlr");
        if (handler.remaining() < 12 || handler.getInt(8) != fourcc("soun")) {
            throw invalid();
        }
        var samples = boxes(required(boxes(required(metadata, "minf")), "stbl"));
        ByteBuffer format = required(samples, "stsd");
        if (format.remaining() < 44 || format.getInt(4) != 1 || format.getInt(12) != fourcc("mp4a")
                || format.getInt(8) < 36 || format.getInt(8) > format.remaining() - 8) {
            throw invalid();
        }
        checkSampleSizes(required(samples, "stsz"), media.remaining());
        ByteBuffer clock = required(metadata, "mdhd");
        if (!clock.hasRemaining()) {
            throw invalid();
        }
        int version = clock.get(0);
        if (version < 0 || version > 1 || clock.remaining() < (version == 0 ? 20 : 32)) {
            throw invalid();
        }
        long scale = Integer.toUnsignedLong(clock.getInt(version == 0 ? 12 : 20));
        long duration = version == 0 ? Integer.toUnsignedLong(clock.getInt(16)) : clock.getLong(24);
        if (scale == 0 || duration <= 0 || duration > scale * 300) {
            throw invalid();
        }
        long milliseconds = duration * 1000 / scale;
        if (milliseconds <= 0 || milliseconds > MAX_DURATION) {
            throw invalid();
        }
        return (int) milliseconds;
    }

    private static void checkSampleSizes(ByteBuffer sizes, int mediaBytes) {
        if (sizes.remaining() < 12) {
            throw invalid();
        }
        long fixed = Integer.toUnsignedLong(sizes.getInt(4));
        long samples = Integer.toUnsignedLong(sizes.getInt(8));
        if (samples == 0 || samples > mediaBytes || fixed > mediaBytes) {
            throw invalid();
        }
        long total = fixed * samples;
        if (fixed == 0) {
            if (samples > (sizes.remaining() - 12) / Integer.BYTES) {
                throw invalid();
            }
            sizes.position(12);
            for (int index = 0; index < samples; index++) {
                long size = Integer.toUnsignedLong(sizes.getInt());
                if (size == 0) {
                    throw invalid();
                }
                total += size;
            }
        }
        if (total > mediaBytes) {
            throw invalid();
        }
    }

    private static Map<String, ByteBuffer> boxes(ByteBuffer input) {
        Map<String, ByteBuffer> result = new HashMap<>();
        while (input.hasRemaining()) {
            if (input.remaining() < 8 || result.size() >= 64) {
                throw invalid();
            }
            long size = Integer.toUnsignedLong(input.getInt());
            byte[] type = new byte[4];
            input.get(type);
            int header = 8;
            if (size == 1) {
                if (input.remaining() < 8) {
                    throw invalid();
                }
                size = input.getLong();
                header = 16;
            }
            if (size < header || size - header > input.remaining()) {
                throw invalid();
            }
            ByteBuffer content = input.slice();
            content.limit((int) (size - header));
            input.position(input.position() + content.limit());
            String name = new String(type, StandardCharsets.US_ASCII);
            if (result.putIfAbsent(name, content) != null && !"free".equals(name)) {
                throw invalid();
            }
        }
        return result;
    }

    private static ByteBuffer required(Map<String, ByteBuffer> boxes, String name) {
        ByteBuffer value = boxes.get(name);
        if (value == null) {
            throw invalid();
        }
        return value;
    }

    private static int fourcc(String value) {
        return ByteBuffer.wrap(value.getBytes(StandardCharsets.US_ASCII)).getInt();
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_VOICE", "Bản ghi AAC/M4A không hợp lệ hoặc quá dài");
    }
}
