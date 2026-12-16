package com.example.chatapp.chat.repository;

import com.example.chatapp.chat.dto.DirectChatDto.Conversation;
import com.example.chatapp.chat.dto.DirectChatDto.Message;
import com.example.chatapp.chat.dto.DirectChatDto.Person;
import com.example.chatapp.chat.dto.DirectChatDto.Voice;
import com.example.chatapp.chat.entity.DirectConversation;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class DirectChatRepository {
    private static final String DIRECT_ACCESS = """
            FROM conversation_members mine
            JOIN direct_conversations d ON d.conversation_id = mine.conversation_id
                AND mine.user_id IN (d.user_low, d.user_high)
            JOIN conversations c ON c.id = d.conversation_id AND c.type = 'DIRECT'
            JOIN conversation_members other ON other.conversation_id = c.id
                AND other.user_id = IF(mine.user_id = d.user_low, d.user_high, d.user_low)
                AND other.left_at IS NULL
            """;

    private static final String CONVERSATIONS = """
            SELECT c.id, c.updated_at, mine.unread_count, other.last_read_message_id,
                peer.id peer_id, peer.display_name peer_name, peer.avatar_file_id peer_avatar,
                m.id message_id, m.client_message_id, m.type, m.original_text, m.created_at,
                sender.id sender_id, sender.display_name sender_name, sender.avatar_file_id sender_avatar,
                a.id attachment_id, a.file_id, f.duration_ms, f.size_bytes, f.mime_type
            """ + DIRECT_ACCESS + """
            JOIN users peer ON peer.id = other.user_id
            LEFT JOIN messages m ON m.conversation_id = c.id AND m.id = c.last_message_id
            LEFT JOIN users sender ON sender.id = m.sender_id
            LEFT JOIN message_attachments a ON a.id = (SELECT MIN(voice.id) FROM message_attachments voice
                WHERE voice.message_id = m.id AND voice.kind = 'VOICE')
            LEFT JOIN files f ON f.id = a.file_id
            WHERE mine.user_id = :me AND mine.left_at IS NULL
            """;

    private static final String MESSAGES = """
            SELECT m.id message_id, m.conversation_id, m.client_message_id, m.type,
                m.original_text, m.created_at, sender.id sender_id,
                sender.display_name sender_name, sender.avatar_file_id sender_avatar,
                a.id attachment_id, a.file_id, f.duration_ms, f.size_bytes, f.mime_type
            FROM messages m JOIN users sender ON sender.id = m.sender_id
            LEFT JOIN message_attachments a ON a.id = (SELECT MIN(voice.id) FROM message_attachments voice
                WHERE voice.message_id = m.id AND voice.kind = 'VOICE')
            LEFT JOIN files f ON f.id = a.file_id
            """;

    private final JdbcClient jdbc;
    private final DirectConversationRepository pairs;

    public DirectChatRepository(JdbcClient jdbc, DirectConversationRepository pairs) {
        this.jdbc = jdbc;
        this.pairs = pairs;
    }

    public List<Person> users(long me, long after, int limit, String pattern) {
        return jdbc.sql("""
                SELECT id peer_id, display_name peer_name, avatar_file_id peer_avatar
                FROM users
                WHERE status = 'ACTIVE' AND id <> :me AND id > :after
                    AND display_name LIKE :pattern ESCAPE '!'
                ORDER BY id LIMIT :limit
                """).param("me", me).param("after", after).param("limit", limit)
                .param("pattern", pattern).query((rs, row) -> person(rs, "peer")).list();
    }

    public boolean lockActiveUser(long id) {
        return jdbc.sql("SELECT id FROM users WHERE id = :id AND status = 'ACTIVE' FOR UPDATE")
                .param("id", id).query(Long.class).optional().isPresent();
    }

    public record Pair(long id, boolean created) {}

    // Both REST routes lock the accounts in the same order inside the caller's transaction.
    public Optional<Pair> openPair(long creator, long peer) {
        long low = Math.min(creator, peer);
        long high = Math.max(creator, peer);
        if (!lockActiveUser(low) || !lockActiveUser(high)) {
            return Optional.empty();
        }
        var existing = pair(low, high);
        return Optional.of(new Pair(existing.orElseGet(() -> create(creator, low, high)), existing.isEmpty()));
    }

    public Optional<Long> pair(long low, long high) {
        return pairs.findByUserLowAndUserHigh(low, high).map(DirectConversation::getId);
    }

    public long create(long creator, long low, long high) {
        var key = new GeneratedKeyHolder();
        jdbc.sql("INSERT INTO conversations (type, created_by) VALUES ('DIRECT', :creator)")
                .param("creator", creator).update(key);
        long id = key.getKey().longValue();
        jdbc.sql("INSERT INTO conversation_members (conversation_id, user_id) VALUES (:id, :low), (:id, :high)")
                .param("id", id).param("low", low).param("high", high).update();
        jdbc.sql("INSERT INTO direct_conversations (conversation_id, user_low, user_high) VALUES (:id, :low, :high)")
                .param("id", id).param("low", low).param("high", high).update();
        return id;
    }

    public Optional<Conversation> conversation(long me, long id) {
        return jdbc.sql(CONVERSATIONS + " AND c.id = :id").param("me", me).param("id", id)
                .query((rs, row) -> conversation(rs)).optional();
    }

    public List<Conversation> conversations(long me, LocalDateTime beforeTime, long beforeId, int limit, String pattern) {
        String cursor = beforeTime == null ? "" :
                " AND (c.updated_at < :beforeTime OR (c.updated_at = :beforeTime AND c.id < :beforeId))";
        var query = jdbc.sql(CONVERSATIONS + " AND peer.display_name LIKE :pattern ESCAPE '!'" + cursor
                + " ORDER BY c.updated_at DESC, c.id DESC LIMIT :limit")
                .param("me", me).param("pattern", pattern).param("limit", limit);
        if (beforeTime != null) {
            query.param("beforeTime", beforeTime).param("beforeId", beforeId);
        }
        return query.query((rs, row) -> conversation(rs)).list();
    }

    public Optional<Long> lockPeer(long me, long id) {
        return jdbc.sql("SELECT other.user_id " + DIRECT_ACCESS + """
                JOIN users peer ON peer.id = other.user_id AND peer.status = 'ACTIVE'
                WHERE mine.user_id = :me AND mine.left_at IS NULL AND c.id = :id
                FOR UPDATE OF c
                """).param("me", me).param("id", id).query(Long.class).optional();
    }

    public List<Message> messages(long id, long cursor, int limit, String pattern, boolean newer) {
        String boundary = newer ? "m.id > :cursor" : "m.id < :cursor";
        String filter = pattern == null ? "" : " AND m.type = 'TEXT' AND m.original_text LIKE :pattern ESCAPE '!'";
        String direction = newer ? "ASC" : "DESC";
        var query = jdbc.sql(MESSAGES + " WHERE m.conversation_id = :id AND " + boundary
                + filter + " ORDER BY m.id " + direction + " LIMIT :limit")
                .param("id", id).param("cursor", cursor).param("limit", limit);
        if (pattern != null) {
            query.param("pattern", pattern);
        }
        return query.query((rs, row) -> message(rs, id)).list();
    }

    public Optional<Message> message(long id, long messageId) {
        return jdbc.sql(MESSAGES + " WHERE m.conversation_id = :id AND m.id = :messageId")
                .param("id", id).param("messageId", messageId)
                .query((rs, row) -> message(rs, id)).optional();
    }

    public List<Message> searchMessages(long me, long before, int limit, String pattern) {
        return jdbc.sql(MESSAGES + """
                JOIN direct_conversations d ON d.conversation_id = m.conversation_id
                    AND :me IN (d.user_low, d.user_high)
                JOIN conversations c ON c.id = d.conversation_id AND c.type = 'DIRECT'
                JOIN conversation_members mine ON mine.conversation_id = c.id
                    AND mine.user_id = :me AND mine.left_at IS NULL
                JOIN conversation_members peer ON peer.conversation_id = c.id
                    AND peer.user_id = IF(:me = d.user_low, d.user_high, d.user_low)
                    AND peer.left_at IS NULL
                WHERE m.id < :before AND m.type = 'TEXT' AND m.original_text LIKE :pattern ESCAPE '!'
                ORDER BY m.id DESC LIMIT :limit
                """).param("me", me).param("before", before).param("pattern", pattern).param("limit", limit)
                .query((rs, row) -> message(rs, rs.getLong("conversation_id"))).list();
    }

    public Optional<Message> sentMessage(long sender, String clientId) {
        return jdbc.sql(MESSAGES + " WHERE m.sender_id = :sender AND m.client_message_id = :clientId")
                .param("sender", sender).param("clientId", clientId)
                .query((rs, row) -> message(rs, rs.getLong("conversation_id"))).optional();
    }

    public void insertMessage(long id, long sender, String clientId, String content) {
        jdbc.sql("""
                INSERT INTO messages (conversation_id, sender_id, client_message_id, original_text)
                VALUES (:id, :sender, :clientId, :content)
                """).param("id", id).param("sender", sender).param("clientId", clientId)
                .param("content", content).update();
    }

    public void insertVoice(long id, long sender, String clientId, String key, long size, int duration) {
        jdbc.sql("""
                INSERT INTO messages (conversation_id, sender_id, client_message_id, type)
                VALUES (:id, :sender, :clientId, 'VOICE')
                """).param("id", id).param("sender", sender).param("clientId", clientId).update();
        var file = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO files (owner_id, kind, original_name, mime_type, size_bytes,
                    duration_ms, storage_key, status, attached_at)
                VALUES (:sender, 'VOICE', 'voice.m4a', 'audio/mp4', :size,
                    :duration, :key, 'ATTACHED', UTC_TIMESTAMP(3))
                """).param("sender", sender).param("size", size).param("duration", duration)
                .param("key", key).update(file);
        jdbc.sql("""
                INSERT INTO message_attachments (conversation_id, message_id, file_id, kind)
                SELECT :id, id, :file, 'VOICE' FROM messages
                WHERE sender_id = :sender AND client_message_id = :clientId
                """).param("id", id).param("file", file.getKey().longValue())
                .param("sender", sender).param("clientId", clientId).update();
    }

    public Optional<String> voiceKey(long conversation, long message) {
        return jdbc.sql("""
                SELECT f.storage_key FROM message_attachments a JOIN files f ON f.id = a.file_id
                JOIN messages m ON m.id = a.message_id AND m.conversation_id = a.conversation_id
                WHERE a.conversation_id = :conversation AND a.message_id = :message
                    AND a.kind = 'VOICE' AND m.type = 'VOICE' AND f.status = 'ATTACHED'
                ORDER BY a.id LIMIT 1
                """).param("conversation", conversation).param("message", message)
                .query(String.class).optional();
    }

    public boolean hasFile(String key) {
        return jdbc.sql("SELECT id FROM files WHERE storage_key = :key")
                .param("key", key).query(Long.class).optional().isPresent();
    }

    public void onSent(long id, long peer, long messageId) {
        jdbc.sql("UPDATE conversations SET last_message_id = :messageId WHERE id = :id")
                .param("messageId", messageId).param("id", id).update();
        jdbc.sql("""
                UPDATE conversation_members SET unread_count = unread_count + 1
                WHERE conversation_id = :id AND user_id = :peer
                """).param("id", id).param("peer", peer).update();
    }

    public boolean markRead(long conversationId, long userId, long messageId) {
        return jdbc.sql("""
                UPDATE conversation_members
                SET last_read_message_id = :messageId,
                    unread_count = (
                        SELECT COUNT(*)
                        FROM messages
                        WHERE conversation_id = :conversationId
                          AND id > :messageId
                          AND sender_id <> :userId
                    )
                WHERE conversation_id = :conversationId
                  AND user_id = :userId
                  AND left_at IS NULL
                  AND (
                      last_read_message_id IS NULL
                      OR last_read_message_id < :messageId
                  )
                """)
                .param("conversationId", conversationId)
                .param("userId", userId)
                .param("messageId", messageId)
                .update() == 1;
    }

    private static Conversation conversation(ResultSet rs) throws SQLException {
        long id = rs.getLong("id");
        Message last = rs.getObject("message_id") == null ? null : message(rs, id);
        return new Conversation(id, person(rs, "peer"), last, rs.getLong("unread_count"),
                rs.getObject("last_read_message_id", Long.class), rs.getObject("updated_at", LocalDateTime.class));
    }

    private static Message message(ResultSet rs, long conversationId) throws SQLException {
        Voice voice = rs.getObject("attachment_id") == null ? null : new Voice(rs.getLong("attachment_id"),
                rs.getInt("duration_ms"), rs.getLong("size_bytes"), rs.getString("mime_type"), rs.getString("file_id"));
        return new Message(rs.getLong("message_id"), conversationId, person(rs, "sender"),
                rs.getString("client_message_id"), rs.getString("type"), rs.getString("original_text"),
                rs.getObject("created_at", LocalDateTime.class), voice);
    }

    private static Person person(ResultSet rs, String prefix) throws SQLException {
        return new Person(rs.getLong(prefix + "_id"), rs.getString(prefix + "_name"),
                rs.getObject(prefix + "_avatar", Long.class));
    }
}
