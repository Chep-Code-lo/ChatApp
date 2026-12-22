package com.example.chatapp.chat.repository;

import com.example.chatapp.user.repository.DirectContactPolicy;
import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import com.example.chatapp.chat.dto.ChatMessageDto.Reply;
import com.example.chatapp.chat.dto.ChatMessageDto.Send;
import com.example.chatapp.chat.dto.ChatMessageDto.Sender;
import com.example.chatapp.chat.dto.ChatMessageDto.Type;
import com.example.chatapp.common.dto.AttachmentDto;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class MessageSendRepository {
    private final JdbcClient jdbc;

    public MessageSendRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public void requireContact(long me, long peer) {
        DirectContactPolicy.requireMessaging(jdbc, me, peer);
    }

    public Optional<String> lockConversation(long user, long conversation) {
        return jdbc.sql("""
                SELECT IF(c.status='CLOSED','CLOSED',c.type) FROM conversations c
                JOIN conversation_members me ON me.conversation_id=c.id AND me.user_id=:user
                WHERE c.id=:id AND ((c.status='ACTIVE' AND me.left_at IS NULL)
                    OR (c.type='GROUP' AND c.status='CLOSED'))
                FOR UPDATE
                """).param("user", user).param("id", conversation).query(String.class).optional();
    }

    public List<Long> recipients(long id) {
        return jdbc.sql("""
                SELECT cm.user_id FROM conversation_members cm
                JOIN users u ON u.id=cm.user_id AND u.status='ACTIVE'
                WHERE cm.conversation_id=:id AND cm.left_at IS NULL
                ORDER BY cm.user_id FOR UPDATE OF cm
                """).param("id", id).query(Long.class).list();
    }

    public record Stored(long id, long conversationId, Type type, String text, Long replyId, boolean forwarded) {}

    // Recheck the reaction after commit and notify only the original message's author.
    public List<String> reactionDevices(long conversation, long message, long actor) {
        return jdbc.sql("""
                SELECT m.sender_id FROM messages m
                JOIN message_reactions r ON r.message_id=m.id AND r.user_id=:actor
                WHERE m.id=:message AND m.conversation_id=:conversation AND m.sender_id<>:actor
                """).param("actor", actor).param("conversation", conversation).param("message", message)
                .query(Long.class).optional().map(author -> activeDevices(conversation, List.of(author)))
                .orElseGet(List::of);
    }

    public List<String> activeDevices(long conversation, List<Long> recipients) {
        if (recipients.isEmpty()) return List.of();
        return jdbc.sql("""
                SELECT DISTINCT d.fcm_token FROM conversation_members cm
                JOIN users u ON u.id=cm.user_id AND u.status='ACTIVE'
                JOIN user_devices d ON d.user_id=cm.user_id
                JOIN auth_sessions s ON s.id=d.session_id AND s.user_id=d.user_id
                WHERE cm.conversation_id=:conversation AND cm.user_id IN (:recipients)
                    AND cm.left_at IS NULL AND s.revoked_at IS NULL AND s.expires_at>UTC_TIMESTAMP(3)
                """).param("conversation", conversation).param("recipients", recipients).query(String.class).list();
    }

    public Optional<Stored> find(long user, String clientId) {
        return jdbc.sql("""
                SELECT id, conversation_id, type, original_text, reply_to_id, forwarded_from_message_id
                FROM messages WHERE sender_id=:user AND client_message_id=:clientId
                """).param("user", user).param("clientId", clientId)
                .query((rs, n) -> new Stored(rs.getLong("id"), rs.getLong("conversation_id"),
                        Type.valueOf(rs.getString("type")), rs.getString("original_text"),
                        rs.getObject("reply_to_id", Long.class), rs.getObject("forwarded_from_message_id") != null))
                .optional();
    }

    public boolean canReply(long conversation, long message) {
        return jdbc.sql("SELECT id FROM messages WHERE id=:id AND conversation_id=:conversation")
                .param("id", message).param("conversation", conversation).query(Long.class).optional().isPresent();
    }

    public long insert(long user, long conversation, Send request) {
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO messages (conversation_id, sender_id, client_message_id, type, original_text, reply_to_id)
                VALUES (:conversation, :user, :clientId, :type, :text, :reply)
                """).param("conversation", conversation).param("user", user)
                .param("clientId", request.clientMessageId().toString()).param("type", request.type().name())
                .param("text", request.text(), Types.VARCHAR).param("reply", request.replyToMessageId(), Types.BIGINT)
                .update(key);
        return key.getKey().longValue();
    }

    public void link(long conversation, long message, Type type, List<Long> ids) {
        String values = String.join(",", java.util.Collections.nCopies(ids.size(), "(?,?,?,?,?)"));
        var query = jdbc.sql("INSERT INTO message_attachments "
                + "(conversation_id,message_id,file_id,kind,position) VALUES " + values);
        for (int i = 0; i < ids.size(); i++) {
            query.params(conversation, message, ids.get(i), type.name(), i);
        }
        if (query.update() != ids.size()) throw new IllegalStateException("Incomplete attachment insert");
    }

    public void advance(long conversation, long message, long user) {
        jdbc.sql("UPDATE conversations SET last_message_id=:message WHERE id=:id")
                .param("message", message).param("id", conversation).update();
        jdbc.sql("""
                UPDATE conversation_members SET unread_count=unread_count+1
                WHERE conversation_id=:id AND left_at IS NULL AND user_id<>:user
                """).param("id", conversation).param("user", user).update();
    }

    public List<AttachmentDto> attachments(long message) {
        return jdbc.sql("""
                SELECT f.id,f.kind,f.original_name,f.mime_type,f.size_bytes,f.duration_ms,
                       f.width,f.height,f.thumbnail_key
                FROM message_attachments a JOIN files f ON f.id=a.file_id
                WHERE a.message_id=:message ORDER BY a.position,a.id
                """).param("message", message).query((rs, n) -> new AttachmentDto(rs.getString("id"),
                AttachmentDto.Kind.valueOf(rs.getString("kind")), rs.getString("original_name"),
                rs.getString("mime_type"), rs.getLong("size_bytes"), rs.getObject("duration_ms", Long.class),
                rs.getObject("width", Integer.class), rs.getObject("height", Integer.class),
                rs.getString("thumbnail_key") != null)).list();
    }

    public Map<String, Long> reactions(long message) {
        Map<String, Long> summary = new LinkedHashMap<>();
        jdbc.sql("""
                SELECT emoji COLLATE utf8mb4_bin AS emoji, COUNT(*) total FROM message_reactions
                WHERE message_id=:id GROUP BY emoji COLLATE utf8mb4_bin
                """)
                .param("id", message).query((rs, n) -> Map.entry(rs.getString("emoji"), rs.getLong("total")))
                .list().forEach(entry -> summary.put(entry.getKey(), entry.getValue()));
        return Map.copyOf(summary);
    }

    public Message response(long message, List<AttachmentDto> files, Map<String, Long> reactions) {
        return jdbc.sql("""
                SELECT m.id,m.conversation_id,m.sender_id,m.client_message_id,m.type,m.original_text,m.created_at,
                    u.display_name,m.reply_to_id,ru.display_name reply_name,LEFT(r.original_text,100) preview
                FROM messages m JOIN users u ON u.id=m.sender_id
                LEFT JOIN messages r ON r.id=m.reply_to_id AND r.conversation_id=m.conversation_id
                LEFT JOIN users ru ON ru.id=r.sender_id WHERE m.id=:id
                """).param("id", message).query((rs, n) -> new Message(rs.getString("id"),
                rs.getString("conversation_id"), new Sender(rs.getString("sender_id"), rs.getString("display_name")),
                rs.getString("client_message_id"), Type.valueOf(rs.getString("type")), rs.getString("original_text"),
                rs.getObject("reply_to_id") == null ? null : new Reply(rs.getString("reply_to_id"),
                        rs.getString("reply_name"), rs.getString("preview")), null, files, reactions,
                rs.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC))).single();
    }
}
