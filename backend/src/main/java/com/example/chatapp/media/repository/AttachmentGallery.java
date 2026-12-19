package com.example.chatapp.media.repository;

import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.ApiException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class AttachmentGallery {
    public record Item(AttachmentDto attachment, String messageId, String senderId, Instant createdAt) {}
    private record Row(long id, Item item) {}
    private final JdbcClient jdbc;

    public CursorPage<Item> list(long user, long conversation, AttachmentDto.Kind type, String cursor, int limit) {
        if (limit < 1) throw invalid();
        limit = Math.min(50, limit);
        long message = Long.MAX_VALUE;
        long attachment = Long.MAX_VALUE;
        if (cursor != null) {
            if (cursor.length() > 128) throw invalid();
            try {
                String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.US_ASCII);
                var parts = decoded.split("/", -1);
                if (parts.length != 4 || !parts[0].equals(Long.toString(conversation))
                        || !parts[1].equals(type.name())) throw invalid();
                message = Long.parseLong(parts[2]);
                attachment = Long.parseLong(parts[3]);
                if (message < 1 || attachment < 1) throw invalid();
            } catch (IllegalArgumentException ex) {
                throw invalid();
            }
        }
        if (jdbc.sql("""
                SELECT 1 FROM conversation_members
                WHERE conversation_id = ? AND user_id = ? AND left_at IS NULL
                """).params(conversation, user).query(Integer.class).optional().isEmpty()) {
            throw new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy hội thoại.");
        }
        var rows = jdbc.sql("""
                SELECT a.id, a.message_id, m.sender_id, m.created_at, f.id AS file_id, f.original_name,
                    f.mime_type, f.size_bytes, f.duration_ms, f.width, f.height, f.thumbnail_key
                FROM message_attachments a
                JOIN conversation_members cm ON cm.conversation_id = a.conversation_id
                    AND cm.user_id = ? AND cm.left_at IS NULL
                JOIN messages m ON m.id = a.message_id
                JOIN files f ON f.id = a.file_id AND f.status = 'ATTACHED'
                WHERE a.conversation_id = ? AND a.kind = ?
                    AND (a.message_id < ? OR (a.message_id = ? AND a.id < ?))
                ORDER BY a.message_id DESC, a.id DESC LIMIT ?
                """).params(user, conversation, type.name(), message, message, attachment, limit + 1)
                .query((r, i) -> new Row(r.getLong("id"), new Item(new AttachmentDto(
                        r.getString("file_id"), type, r.getString("original_name"), r.getString("mime_type"),
                        r.getLong("size_bytes"), r.getObject("duration_ms", Long.class),
                        r.getObject("width", Integer.class), r.getObject("height", Integer.class),
                        r.getString("thumbnail_key") != null), r.getString("message_id"), r.getString("sender_id"),
                        r.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)))).list();
        String next = null;
        if (rows.size() > limit) {
            Row last = rows.get(limit - 1);
            String key = conversation + "/" + type + "/" + last.item.messageId + "/" + last.id;
            next = Base64.getUrlEncoder().withoutPadding().encodeToString(key.getBytes(StandardCharsets.US_ASCII));
        }
        return CursorPage.of(rows.stream().limit(limit).map(Row::item).toList(), next);
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Tham số phân trang không hợp lệ.");
    }
}
