package com.example.chatapp.chat.repository;

import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import com.example.chatapp.chat.dto.ConversationDto.LastCall;
import com.example.chatapp.chat.dto.ConversationDto.Member;
import com.example.chatapp.chat.dto.ConversationDto.Summary;
import com.example.chatapp.common.exception.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ConversationRepository {
    public record View(long id, long recipient, String type, String name, String avatar,
                       Long lastId, long unread, Instant updatedAt, LastCall call) {
        public Summary summary(Message latest) {
            var preview = call != null && (latest == null || call.endedAt().isAfter(latest.createdAt())) ? call : null;
            return new Summary(Long.toString(id), type, name, avatar, latest, unread, updatedAt, preview);
        }
    }

    private static final String VIEWS = """
            SELECT c.id,me.user_id,c.type,COALESCE(peer.display_name,c.title) AS name,
                   IF(c.type='DIRECT',peer.avatar_file_id,c.avatar_file_id) AS avatar,
                   c.last_message_id,me.unread_count,
                   GREATEST(c.updated_at,COALESCE(last_call.ended_at,c.updated_at)) AS updated_at,
                   last_call.caller_id,last_call.media,last_call.status,last_call.ended_at
            FROM conversation_members me JOIN conversations c ON c.id=me.conversation_id
            LEFT JOIN direct_conversations d ON d.conversation_id=c.id AND me.user_id IN (d.user_low,d.user_high)
            LEFT JOIN users peer ON peer.id=IF(d.user_low=me.user_id,d.user_high,d.user_low)
            LEFT JOIN LATERAL (
                SELECT r.caller_id,r.media,r.status,r.ended_at,r.id*2+1 AS entry_id
                FROM call_rooms r JOIN call_room_members p ON p.room_id=r.id AND p.user_id=me.user_id
                WHERE r.conversation_id=c.id AND r.ended_at IS NOT NULL
                UNION ALL
                SELECT v.caller_id,'AUDIO',v.status,v.ended_at,v.id*2
                FROM calls v
                WHERE v.ended_at IS NOT NULL AND ((v.caller_id=d.user_low AND v.callee_id=d.user_high)
                    OR (v.caller_id=d.user_high AND v.callee_id=d.user_low))
                ORDER BY ended_at DESC,entry_id DESC LIMIT 1
            ) last_call ON TRUE
            WHERE me.left_at IS NULL AND (c.type='GROUP' OR peer.id IS NOT NULL)
            """;

    private final JdbcClient jdbc;

    public ConversationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<View> list(long user, String keyword, LocalDateTime before, long beforeId, int limit, String type) {
        String filter = keyword.isEmpty() ? "" : " AND COALESCE(peer.display_name,c.title) LIKE :pattern ESCAPE '!'";
        if (type != null) filter += " AND c.type=:type";
        String boundary = before == null ? "" :
                " WHERE updated_at < :time OR (updated_at = :time AND id < :id)";
        var query = jdbc.sql("SELECT * FROM (" + VIEWS + " AND me.user_id=:user" + filter + ") directory" + boundary
                + " ORDER BY updated_at DESC,id DESC LIMIT :limit")
                .param("user", user).param("limit", limit);
        if (!keyword.isEmpty()) query.param("pattern", pattern(keyword));
        if (type != null) query.param("type", type);
        if (before != null) query.param("time", before).param("id", beforeId);
        return query.query(this::view).list();
    }

    public List<View> views(long conversation, Collection<Long> recipients) {
        if (recipients.isEmpty()) return List.of();
        return jdbc.sql(VIEWS + " AND c.id=:id AND me.user_id IN (:users)")
                .param("id", conversation).param("users", recipients).query(this::view).list();
    }

    private View view(ResultSet rs, int row) throws SQLException {
        var ended = rs.getObject("ended_at", LocalDateTime.class);
        var call = ended == null ? null : new LastCall(rs.getString("caller_id"), rs.getString("media"),
                rs.getString("status"), ended.toInstant(ZoneOffset.UTC));
        return new View(rs.getLong("id"), rs.getLong("user_id"), rs.getString("type"),
                rs.getString("name"), rs.getString("avatar"), rs.getObject("last_message_id", Long.class),
                rs.getLong("unread_count"), rs.getObject("updated_at", LocalDateTime.class).toInstant(ZoneOffset.UTC), call);
    }

    public List<Member> members(long conversation) {
        return jdbc.sql("""
                SELECT cm.user_id,u.display_name,u.avatar_file_id,cm.last_read_message_id
                FROM conversation_members cm JOIN users u ON u.id=cm.user_id
                WHERE cm.conversation_id=:id AND cm.left_at IS NULL
                  AND (u.status='ACTIVE' OR EXISTS (SELECT 1 FROM direct_conversations d WHERE d.conversation_id=cm.conversation_id))
                ORDER BY cm.user_id
                """).param("id", conversation).query((rs, row) -> new Member(rs.getString("user_id"),
                rs.getString("display_name"), rs.getString("avatar_file_id"), rs.getString("last_read_message_id"))).list();
    }

    public void requireMember(long user, long conversation) {
        if (jdbc.sql("""
                SELECT user_id FROM conversation_members
                WHERE conversation_id=:id AND user_id=:user AND left_at IS NULL
                """).param("user", user).param("id", conversation).query(Long.class).optional().isEmpty()) {
            throw missing();
        }
    }

    public List<Long> history(long conversation, Long cursor, boolean newer, String keyword, int limit) {
        String boundary = cursor == null ? "" : (newer ? " AND id>:cursor" : " AND id<:cursor");
        String filter = keyword.isEmpty() ? "" : " AND original_text LIKE :pattern ESCAPE '!'";
        String order = newer ? " ORDER BY id ASC" : " ORDER BY id DESC";
        var query = jdbc.sql("SELECT id FROM messages WHERE conversation_id=:id" + boundary + filter + order
                + " LIMIT :limit").param("id", conversation).param("limit", limit);
        if (cursor != null) query.param("cursor", cursor);
        if (!keyword.isEmpty()) query.param("pattern", pattern(keyword));
        return query.query(Long.class).list();
    }

    private static String pattern(String keyword) {
        return "%" + keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    public List<Long> recipients(long conversation) {
        return jdbc.sql("""
                SELECT cm.user_id FROM conversation_members cm JOIN users u ON u.id=cm.user_id
                WHERE cm.conversation_id=:id AND cm.left_at IS NULL AND u.status='ACTIVE'
                """).param("id", conversation).query(Long.class).list();
    }

    public boolean advanceRead(long user, long conversation, long message) {
        // Joining a group exposes earlier history, but reading it must never create unread messages.
        return jdbc.sql("""
                UPDATE conversation_members
                SET last_read_message_id=:message,
                    unread_count=LEAST(unread_count,(SELECT COUNT(*) FROM messages
                        WHERE conversation_id=:id AND id>:message AND sender_id<>:user))
                WHERE user_id=:user AND conversation_id=:id AND left_at IS NULL
                      AND (last_read_message_id IS NULL OR last_read_message_id<:message)
                """).param("message", message).param("user", user).param("id", conversation).update() == 1;
    }

    public static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy hội thoại hoặc tin nhắn");
    }
}
