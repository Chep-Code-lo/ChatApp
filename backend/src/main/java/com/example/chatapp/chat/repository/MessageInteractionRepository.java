package com.example.chatapp.chat.repository;

import com.example.chatapp.chat.dto.MessageInteractionDto.Reaction;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class MessageInteractionRepository {
    private final JdbcClient jdbc;

    public record SavedForward(String requestHash, String resultJson) {}

    // The reservation and its final result commit together. A duplicate waits for the winner.
    public Optional<SavedForward> reserve(long user, UUID requestId, String hash) {
        try {
            jdbc.sql("""
                    INSERT INTO forward_requests(sender_id,client_request_id,request_hash,result_json)
                    VALUES (?,?,?,JSON_ARRAY())
                    """).params(user, requestId.toString(), hash).update();
            return Optional.empty();
        } catch (DuplicateKeyException duplicate) {
            return Optional.of(jdbc.sql("""
                    SELECT request_hash,result_json FROM forward_requests
                    WHERE sender_id=? AND client_request_id=?
                    """).params(user, requestId.toString())
                    .query((rs, row) -> new SavedForward(rs.getString(1), rs.getString(2))).single());
        }
    }

    public void saveResult(long user, UUID requestId, String json) {
        int count = jdbc.sql("""
                UPDATE forward_requests SET result_json=? WHERE sender_id=? AND client_request_id=?
                """).params(json, user, requestId.toString()).update();
        if (count != 1) throw new IllegalStateException("Missing forward reservation");
    }

    public long copyMessage(long source, long user, long destination) {
        var key = new GeneratedKeyHolder();
        int count = jdbc.sql("""
                INSERT INTO messages(conversation_id,sender_id,client_message_id,type,original_text,
                                     forwarded_from_message_id)
                SELECT ?,?,?,type,original_text,COALESCE(forwarded_from_message_id,id)
                FROM messages WHERE id=?
                """).params(destination, user, UUID.randomUUID().toString(), source).update(key);
        if (count != 1) throw new IllegalStateException("Missing source message");
        return key.getKey().longValue();
    }

    public void copyAttachments(long source, long destination, long message) {
        jdbc.sql("""
                INSERT INTO message_attachments(conversation_id,message_id,file_id,kind,position)
                SELECT ?,?,file_id,kind,position FROM message_attachments
                WHERE message_id=? ORDER BY position,id
                """).params(destination, message, source).update();
    }

    public boolean putReaction(long conversation, long message, long user, String emoji) {
        var current = jdbc.sql("SELECT emoji FROM message_reactions WHERE message_id=? AND user_id=?")
                .params(message, user).query(String.class).optional();
        if (current.isPresent()) {
            if (current.get().equals(emoji)) return false;
            jdbc.sql("UPDATE message_reactions SET emoji=? WHERE message_id=? AND user_id=?")
                    .params(emoji, message, user).update();
        } else {
            jdbc.sql("INSERT INTO message_reactions(conversation_id,message_id,user_id,emoji) VALUES (?,?,?,?)")
                    .params(conversation, message, user, emoji).update();
        }
        return true;
    }

    public boolean removeReaction(long message, long user) {
        return jdbc.sql("DELETE FROM message_reactions WHERE message_id=? AND user_id=?")
                .params(message, user).update() == 1;
    }

    public List<Reaction> reactions(long message, long after, int limit) {
        return jdbc.sql("""
                SELECT r.user_id,u.display_name,r.emoji FROM message_reactions r
                JOIN users u ON u.id=r.user_id
                WHERE r.message_id=? AND r.user_id>? ORDER BY r.user_id LIMIT ?
                """).params(message, after, limit)
                .query((rs, row) -> new Reaction(rs.getString(1), rs.getString(2), rs.getString(3))).list();
    }
}
