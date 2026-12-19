package com.example.chatapp.chat.repository;

import com.example.chatapp.chat.dto.ChatMessageDto.Forward;
import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import com.example.chatapp.chat.dto.ChatMessageDto.Reply;
import com.example.chatapp.chat.dto.ChatMessageDto.Sender;
import com.example.chatapp.chat.dto.ChatMessageDto.Type;
import com.example.chatapp.chat.dto.ConversationDto.Summary;
import com.example.chatapp.common.dto.AttachmentDto;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ConversationListRepository {
    // Limit conversations first. UNION ALL avoids multiplying files by the number of reactions.
    private static final String SQL = """
            WITH page AS (
                SELECT c.id,c.type,c.updated_at,c.last_message_id,me.unread_count,
                       IF(c.type='DIRECT',peer.display_name,c.title) AS display_name,
                       IF(c.type='DIRECT',peer.avatar_file_id,c.avatar_file_id) AS avatar
                FROM conversation_members me
                JOIN conversations c ON c.id=me.conversation_id AND c.status='ACTIVE'
                LEFT JOIN direct_conversations d ON d.conversation_id=c.id
                    AND me.user_id IN (d.user_low,d.user_high)
                LEFT JOIN users peer ON peer.id=IF(me.user_id=d.user_low,d.user_high,d.user_low)
                WHERE me.user_id=:user AND me.left_at IS NULL
                    AND (c.type='GROUP' OR peer.id IS NOT NULL)
                    %s
                ORDER BY c.updated_at DESC,c.id DESC LIMIT :size
            ), extras AS (
                SELECT a.message_id,a.file_id,a.position,NULL AS emoji,NULL AS total
                FROM page p JOIN message_attachments a ON a.message_id=p.last_message_id
                UNION ALL
                SELECT r.message_id,NULL,NULL,r.emoji,COUNT(*)
                FROM page p JOIN message_reactions r ON r.message_id=p.last_message_id
                GROUP BY r.message_id,r.emoji
            )
            SELECT p.*,m.sender_id,s.display_name AS sender,m.client_message_id,m.type AS message_type,
                   m.original_text,m.created_at,m.reply_to_id,ru.display_name AS reply_name,
                   LEFT(reply.original_text,100) AS preview,src.created_at AS source_time,
                   su.display_name AS source_name,x.emoji,x.total,f.id AS file_id,f.kind,f.original_name,
                   f.mime_type,f.size_bytes,f.duration_ms,f.width,f.height,f.thumbnail_key IS NOT NULL AS thumbnail
            FROM page p
            LEFT JOIN messages m ON m.id=p.last_message_id AND m.conversation_id=p.id
            LEFT JOIN users s ON s.id=m.sender_id
            LEFT JOIN messages reply ON reply.id=m.reply_to_id AND reply.conversation_id=p.id
            LEFT JOIN users ru ON ru.id=reply.sender_id
            LEFT JOIN messages src ON src.id=m.forwarded_from_message_id
            LEFT JOIN users su ON su.id=src.sender_id
            LEFT JOIN extras x ON x.message_id=m.id
            LEFT JOIN files f ON f.id=x.file_id
            ORDER BY p.updated_at DESC,p.id DESC,x.position,x.file_id
            """;

    private final JdbcClient jdbc;

    public ConversationListRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Summary get(long user, long id) {
        return jdbc.sql(SQL.formatted("AND c.id=:id")).param("id", id).param("user", user)
                .param("size", 1).query(ConversationListRepository::readPage).stream().findFirst().orElse(null);
    }

    public List<Summary> list(long user, String keyword, LocalDateTime time, long id, int size) {
        String filter = keyword.isEmpty() ? "" :
                " AND LOCATE(:keyword,IF(c.type='DIRECT',peer.display_name,c.title))>0";
        if (time != null) {
            filter += " AND (c.updated_at<:time OR (c.updated_at=:time AND c.id<:id))";
        }
        var query = jdbc.sql(SQL.formatted(filter)).param("user", user).param("size", size);
        if (!keyword.isEmpty()) query.param("keyword", keyword);
        if (time != null) query.param("time", time).param("id", id);
        return query.query(ConversationListRepository::readPage);
    }

    private static List<Summary> readPage(ResultSet rs) throws SQLException {
        List<Summary> items = new ArrayList<>();
        boolean more = rs.next();
        while (more) {
            String id = rs.getString("id");
            List<AttachmentDto> files = new ArrayList<>();
            Map<String, Long> reactions = new LinkedHashMap<>();
            Message message = rs.getString("last_message_id") == null ? null : new Message(
                    rs.getString("last_message_id"), id, new Sender(rs.getString("sender_id"), rs.getString("sender")),
                    rs.getString("client_message_id"), Type.valueOf(rs.getString("message_type")),
                    rs.getString("original_text"), rs.getString("reply_to_id") == null ? null :
                    new Reply(rs.getString("reply_to_id"), rs.getString("reply_name"), rs.getString("preview")),
                    rs.getString("source_time") == null ? null :
                    new Forward(rs.getString("source_name"), instant(rs, "source_time")),
                    files, reactions, instant(rs, "created_at"));
            items.add(new Summary(id, rs.getString("type"), rs.getString("display_name"), rs.getString("avatar"),
                    message, rs.getLong("unread_count"), instant(rs, "updated_at")));
            do {
                if (rs.getString("file_id") != null) {
                    files.add(new AttachmentDto(rs.getString("file_id"), AttachmentDto.Kind.valueOf(rs.getString("kind")),
                            rs.getString("original_name"), rs.getString("mime_type"), rs.getLong("size_bytes"),
                            rs.getObject("duration_ms", Long.class), rs.getObject("width", Integer.class),
                            rs.getObject("height", Integer.class), rs.getBoolean("thumbnail")));
                }
                if (rs.getString("emoji") != null) reactions.put(rs.getString("emoji"), rs.getLong("total"));
                more = rs.next();
            } while (more && id.equals(rs.getString("id")));
        }
        return items;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getObject(column, LocalDateTime.class).toInstant(ZoneOffset.UTC);
    }
}
