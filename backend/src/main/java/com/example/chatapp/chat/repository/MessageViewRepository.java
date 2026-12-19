package com.example.chatapp.chat.repository;

import com.example.chatapp.chat.dto.ChatMessageDto.Forward;
import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import com.example.chatapp.chat.dto.ChatMessageDto.Reply;
import com.example.chatapp.chat.dto.ChatMessageDto.Sender;
import com.example.chatapp.chat.dto.ChatMessageDto.Type;
import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.common.exception.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class MessageViewRepository {
    private final JdbcClient jdbc;

    public MessageViewRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public long requireVisible(long user, long message) {
        return jdbc.sql("""
                SELECT m.conversation_id FROM messages m
                JOIN conversation_members me ON me.conversation_id=m.conversation_id
                WHERE m.id=:id AND me.user_id=:user AND me.left_at IS NULL
                """).param("id", message).param("user", user).query(Long.class).optional()
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy tin nhắn"));
    }

    /** Only pass IDs from an authorized conversation or a write in the caller's transaction. */
    public Map<Long, Message> load(Collection<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        Map<Long, List<AttachmentDto>> files = attachments(ids);
        Map<Long, Map<String, Long>> reactions = reactions(ids);
        Map<Long, Message> result = new HashMap<>();
        jdbc.sql("""
                SELECT m.id,m.conversation_id,m.sender_id,m.client_message_id,m.type,m.original_text,m.created_at,
                       u.display_name,m.reply_to_id,ru.display_name reply_name,LEFT(r.original_text,100) preview,
                       origin.created_at original_time,ou.display_name original_sender
                FROM messages m JOIN users u ON u.id=m.sender_id
                LEFT JOIN messages r ON r.id=m.reply_to_id AND r.conversation_id=m.conversation_id
                LEFT JOIN users ru ON ru.id=r.sender_id
                LEFT JOIN messages origin ON origin.id=m.forwarded_from_message_id
                LEFT JOIN users ou ON ou.id=origin.sender_id
                WHERE m.id IN (:ids)
                """).param("ids", ids).query((rs, row) -> {
                    long id = rs.getLong("id");
                    return message(rs, files.getOrDefault(id, List.of()), reactions.getOrDefault(id, Map.of()));
                }).list().forEach(message -> result.put(Long.valueOf(message.messageId()), message));
        return result;
    }

    private Message message(ResultSet rs, List<AttachmentDto> files, Map<String, Long> reactions) throws SQLException {
        var reply = rs.getString("reply_to_id");
        var origin = rs.getObject("original_time", LocalDateTime.class);
        return new Message(rs.getString("id"), rs.getString("conversation_id"),
                new Sender(rs.getString("sender_id"), rs.getString("display_name")),
                rs.getString("client_message_id"), Type.valueOf(rs.getString("type")), rs.getString("original_text"),
                reply == null ? null : new Reply(reply, rs.getString("reply_name"), rs.getString("preview")),
                origin == null ? null : new Forward(rs.getString("original_sender"), origin.toInstant(ZoneOffset.UTC)),
                List.copyOf(files), Map.copyOf(reactions),
                rs.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC));
    }

    // Separate batched queries prevent a cartesian product between attachments and reactions.
    private Map<Long, List<AttachmentDto>> attachments(Collection<Long> ids) {
        var result = new HashMap<Long, List<AttachmentDto>>();
        jdbc.sql("""
                SELECT a.message_id,f.id,f.kind,f.original_name,f.mime_type,f.size_bytes,
                       f.duration_ms,f.width,f.height,f.thumbnail_key
                FROM message_attachments a JOIN files f ON f.id=a.file_id
                WHERE a.message_id IN (:ids) ORDER BY a.message_id,a.position,a.id
                """).param("ids", ids).query(rs -> {
                    result.computeIfAbsent(rs.getLong("message_id"), key -> new ArrayList<>())
                            .add(new AttachmentDto(rs.getString("id"), AttachmentDto.Kind.valueOf(rs.getString("kind")),
                                    rs.getString("original_name"), rs.getString("mime_type"), rs.getLong("size_bytes"),
                                    rs.getObject("duration_ms", Long.class), rs.getObject("width", Integer.class),
                                    rs.getObject("height", Integer.class), rs.getString("thumbnail_key") != null));
                });
        return result;
    }

    private Map<Long, Map<String, Long>> reactions(Collection<Long> ids) {
        var result = new HashMap<Long, Map<String, Long>>();
        jdbc.sql("""
                SELECT message_id,emoji COLLATE utf8mb4_bin AS emoji,COUNT(*) AS total
                FROM message_reactions WHERE message_id IN (:ids)
                GROUP BY message_id,emoji COLLATE utf8mb4_bin
                """).param("ids", ids).query(rs -> {
                    result.computeIfAbsent(rs.getLong("message_id"), key -> new HashMap<>())
                            .put(rs.getString("emoji"), rs.getLong("total"));
                });
        return result;
    }
}
