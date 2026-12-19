package com.example.chatapp.chat.dto;

import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import com.example.chatapp.common.exception.ApiException;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;

public final class MessageInteractionDto {
    private MessageInteractionDto() {}

    public record ForwardRequest(UUID clientRequestId, List<String> conversationIds) {
        public ForwardRequest {
            if (clientRequestId == null || conversationIds == null || conversationIds.isEmpty()
                    || conversationIds.size() > 5 || new HashSet<>(conversationIds).size() != conversationIds.size()) {
                throw invalid();
            }
            for (String value : conversationIds) {
                try {
                    long id = Long.parseLong(value);
                    if (id <= 0 || !Long.toString(id).equals(value)) throw invalid();
                } catch (NumberFormatException failure) {
                    throw invalid();
                }
            }
            conversationIds = List.copyOf(conversationIds);
        }
    }

    public record ForwardResult(List<Message> messages, boolean created) {}

    public record ReactionRequest(String emoji) {
        public ReactionRequest {
            if (!singleEmoji(emoji)) throw invalid();
        }
    }

    public record Reaction(String userId, String displayName, String emoji) {}

    public record ReactionUpdated(String messageId, String conversationId, String userId, String emoji,
                                  Map<String, Long> reactionSummary) {}

    private static final Pattern GRAPHEME = Pattern.compile("\\X");
    private static final Pattern KEYCAP = Pattern.compile("[0-9#*]\\x{FE0F}?\\x{20E3}");
    private static final Pattern FLAG = Pattern.compile("[\\x{1F1E6}-\\x{1F1FF}]{2}");
    private static final Pattern SUBDIVISION_FLAG =
            Pattern.compile("\\x{1F3F4}[\\x{E0061}-\\x{E007A}]+\\x{E007F}");

    // A single grapheme can also be plain text or an invalid emoji sequence.
    private static boolean singleEmoji(String value) {
        if (value == null || value.isEmpty() || value.length() > 64 || value.codePointCount(0, value.length()) > 32
                || !GRAPHEME.matcher(value).matches()) return false;
        if (KEYCAP.matcher(value).matches() || FLAG.matcher(value).matches()
                || SUBDIVISION_FLAG.matcher(value).matches()) return true;
        int[] points = value.codePoints().toArray();
        int i = 0;
        while (i < points.length) {
            int base = points[i++];
            boolean hair = i > 1 && base >= 0x1F9B0 && base <= 0x1F9B3;
            if (!Character.isEmoji(base) || (Character.isEmojiComponent(base) && !hair)) return false;
            if (i < points.length && points[i] == 0xFE0F) i++;
            if (i < points.length && Character.isEmojiModifier(points[i])) {
                if (!Character.isEmojiModifierBase(base)) return false;
                i++;
            }
            if (i == points.length) return true;
            if (points[i++] != 0x200D) return false;
        }
        return false;
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                "Danh sách hội thoại hoặc cảm xúc không hợp lệ");
    }
}
