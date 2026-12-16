package com.example.chatapp.media.validation;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.media.entity.MediaFile.Kind;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Set;
import java.util.zip.ZipFile;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Component
@RequiredArgsConstructor
public class MediaInspector {
    private final MediaTools tools;
    private final JsonMapper json;

    public record Metadata(Kind kind, String mime, Integer width, Integer height, Integer duration, String format) {
        static Metadata document(String mime) {
            return new Metadata(Kind.FILE, mime, null, null, null, null);
        }
    }

    public Metadata inspect(Path path, Kind requested, Long fallback) throws IOException {
        long bytes = Files.size(path);
        if (requested != null) MediaSizeValidator.validateMaxSize(requested, bytes);
        byte[] header;
        try (var input = Files.newInputStream(path)) {
            header = input.readNBytes(32);
        }
        String magic = HexFormat.of().formatHex(header);
        String ascii = new String(header, StandardCharsets.ISO_8859_1);
        String format = null;
        if (magic.startsWith("ffd8ff")) format = "jpeg_pipe";
        else if (magic.startsWith("89504e470d0a1a0a")) format = "png_pipe";
        else if (ascii.startsWith("RIFF") && ascii.startsWith("WEBP", 8)) format = "webp_pipe";
        else if (ascii.startsWith("OggS")) format = "ogg";
        else if (ascii.startsWith("ftyp", 4) && ascii.length() >= 12
                && ascii.substring(8, 12).matches("iso.|mp4.|M4[AV] |avc1|MSNV|dash")) format = "mov";

        Kind kind = switch (format == null ? "" : format) {
            case "" -> Kind.FILE;
            case "mov" -> requested == Kind.VOICE ? Kind.VOICE : Kind.VIDEO;
            case "ogg" -> Kind.VOICE;
            default -> Kind.IMAGE;
        };
        if ((requested != null && requested != kind) || (kind == Kind.VOICE && requested == null)) {
            throw unsupported();
        }
        MediaSizeValidator.validateMaxSize(kind, bytes);
        if (kind == Kind.FILE) return Metadata.document(document(path, magic, ascii));
        JsonNode info = json.readTree(tools.inspect(path, format));
        JsonNode streams = info.path("streams");
        if (streams.isEmpty() || streams.size() > 8) throw unsupported();
        if (kind == Kind.VOICE) {
            JsonNode stream = streams.path(0);
            String codec = stream.path("codec_name").asString("");
            if (streams.size() != 1 || !"audio".equals(stream.path("codec_type").asString(""))
                    || stream.path("sample_rate").asInt(0) <= 0
                    || ("mov".equals(format) ? !"aac".equals(codec) : !Set.of("opus", "vorbis", "flac").contains(codec))) {
                throw unsupported();
            }
            int ms = VoiceValidator.resolveDurationMs(duration(info, stream), fallback);
            return new Metadata(kind, "mov".equals(format) ? "audio/mp4" : "audio/ogg", null, null, ms, format);
        }
        for (JsonNode stream : streams) {
            if (!"video".equals(stream.path("codec_type").asString(""))) continue;
            int width = stream.path("width").asInt(0);
            int height = stream.path("height").asInt(0);
            if (width <= 0 || height <= 0 || (long) width * height > 16_777_216L) throw unsupported();
            String mime = switch (format) {
                case "jpeg_pipe" -> "image/jpeg";
                case "png_pipe" -> "image/png";
                case "webp_pipe" -> "image/webp";
                default -> "video/mp4";
            };
            Duration duration = kind == Kind.VIDEO ? duration(info, stream) : null;
            if (duration != null && duration.toMillis() > Integer.MAX_VALUE) throw unsupported();
            return new Metadata(kind, mime, width, height, duration == null ? null : (int) duration.toMillis(), format);
        }
        throw unsupported();
    }

    private static Duration duration(JsonNode info, JsonNode stream) {
        Duration longest = null;
        for (JsonNode node : new JsonNode[]{info.path("format"), stream}) {
            String value = node.path("duration").asString("");
            if (value.isBlank() || value.equals("N/A")) continue;
            try {
                Duration duration = Duration.ofNanos(new BigDecimal(value).movePointRight(9).longValueExact());
                if (duration.isNegative() || duration.isZero()) throw unsupported();
                if (longest == null || longest.compareTo(duration) < 0) longest = duration;
            } catch (NumberFormatException | ArithmeticException e) {
                throw unsupported();
            }
        }
        return longest;
    }

    private static String document(Path path, String magic, String ascii) throws IOException {
        if (ascii.startsWith("%PDF-")) {
            if (!ascii.matches("(?s)%PDF-(1[.][0-7]|2[.]0)[\\r\\n].*")) throw unsupported();
            // Read only the trailer, even for large documents. A magic prefix alone is insufficient.
            long bytes = Files.size(path);
            try (var input = Files.newInputStream(path)) {
                input.skipNBytes(Math.max(0, bytes - 2048));
                String trailer = new String(input.readNBytes(2048), StandardCharsets.ISO_8859_1);
                int offset = trailer.lastIndexOf("startxref");
                if (offset < 0 || !trailer.substring(offset).matches("startxref\\s+[0-9]+\\s+%%EOF\\s*")) {
                    throw unsupported();
                }
            }
            return "application/pdf";
        }
        if (magic.startsWith("504b0304") || magic.startsWith("504b0506")) {
            try (var zip = new ZipFile(path.toFile())) {
                if (zip.getEntry("[Content_Types].xml") != null) {
                    String prefix = "application/vnd.openxmlformats-officedocument.";
                    if (zip.getEntry("word/document.xml") != null) return prefix + "wordprocessingml.document";
                    if (zip.getEntry("xl/workbook.xml") != null) return prefix + "spreadsheetml.sheet";
                    if (zip.getEntry("ppt/presentation.xml") != null) return prefix + "presentationml.presentation";
                }
                return "application/zip";
            } catch (java.util.zip.ZipException | IllegalArgumentException ex) {
                throw unsupported();
            }
        }
        if (magic.startsWith("d0cf11e0a1b11ae1")) return office(path);
        try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            char[] buffer = new char[8192];
            for (int n; (n = reader.read(buffer)) != -1;) {
                for (int i = 0; i < n; i++) {
                    char c = buffer[i];
                    if (Character.isISOControl(c) && !Character.isWhitespace(c)) throw unsupported();
                }
            }
        } catch (java.nio.charset.CharacterCodingException ex) {
            throw unsupported();
        }
        return "text/plain";
    }

    private static String office(Path path) throws IOException {
        try (var input = new java.io.BufferedInputStream(Files.newInputStream(path))) {
            byte[] block = new byte[128];
            while (input.readNBytes(block, 0, block.length) == block.length) {
                if (block[66] != 2) continue;
                String name = new String(block, 0, 64, StandardCharsets.UTF_16LE).trim();
                if (name.equals("WordDocument")) return "application/msword";
                if (name.equals("Workbook") || name.equals("Book")) return "application/vnd.ms-excel";
                if (name.equals("PowerPoint Document")) return "application/vnd.ms-powerpoint";
            }
        }
        throw unsupported();
    }

    static ApiException unsupported() {
        return new ApiException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "UNSUPPORTED_MEDIA_TYPE",
                "Định dạng tệp không được hỗ trợ.");
    }
}
