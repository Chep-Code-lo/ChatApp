package com.example.chatapp.chat.dto;

import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.common.exception.ApiException;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;

public final class ChatMessageDto {
    private ChatMessageDto() {}

    public enum Type { TEXT, IMAGE, VIDEO, FILE, VOICE }

    public record Send(UUID clientMessageId, Type type, String text, Long replyToMessageId,
                       List<String> attachmentIds) {
        public Send {
            attachmentIds = attachmentIds == null ? List.of() : attachmentIds;
            if (clientMessageId == null || type == null || attachmentIds.size() > 10
                    || (text != null && text.codePointCount(0, text.length()) > 4000)
                    || (replyToMessageId != null && replyToMessageId <= 0)) {
                throw invalid();
            }
            if (type == Type.TEXT) {
                if (text == null || text.isBlank() || !attachmentIds.isEmpty()) throw invalid();
            } else if (attachmentIds.isEmpty() || (type == Type.VOICE && (text != null || attachmentIds.size() != 1))) {
                throw invalid();
            }
            // MediaFile uses BIGINT and AttachmentDto serializes its ID as a decimal string.
            for (String value : attachmentIds) {
                try {
                    long id = Long.parseLong(value);
                    if (id <= 0 || !Long.toString(id).equals(value)) throw invalid();
                } catch (NumberFormatException failure) {
                    throw invalid();
                }
            }
            if (new HashSet<>(attachmentIds).size() != attachmentIds.size()) throw invalid();
            attachmentIds = List.copyOf(attachmentIds);
        }

        private static ApiException invalid() {
            return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Dữ liệu tin nhắn không hợp lệ");
        }
    }

    public record Sender(String userId, String displayName) {}
    public record Reply(String messageId, String senderName, String preview) {}
    public record Forward(String senderName, Instant originalCreatedAt) {}
    public record Message(String messageId, String conversationId, Sender sender, String clientMessageId,
                          Type type, String text, Reply replyTo, Forward forwardedFrom,
                          List<AttachmentDto> attachments, Map<String, Long> reactionSummary, Instant createdAt) {}
    public record Result(Message message, boolean created) {}
}
