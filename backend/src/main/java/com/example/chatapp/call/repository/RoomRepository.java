package com.example.chatapp.call.repository;

import com.example.chatapp.common.dto.ActivityCursor;
import com.example.chatapp.common.security.CurrentUser;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class RoomRepository {
    private final JdbcClient db;

    public record Room(long id, long conversationId, long callerId, String media, String status,
                       String title, String callerName, Long avatarFileId, LocalDateTime createdAt,
                       LocalDateTime connectedAt, LocalDateTime endedAt) {}
    public record Member(long userId, String displayName, Long avatarFileId, String state, String sessionId,
                         boolean mediaReady) {
        public boolean owns(CurrentUser me) {
            return me.userId() == userId && "JOINED".equals(state) && me.sessionId().toString().equals(sessionId);
        }
    }
    public record Entry(String callId, String callerId, String callerName, String media, String status, Instant createdAt,
                        Instant connectedAt, Instant endedAt, long durationSeconds) {}

    private static final String ROOM = """
            SELECT r.id,r.conversation_id,r.caller_id,r.media,r.status,c.title,
                   u.display_name AS caller_name,u.avatar_file_id,r.created_at,r.connected_at,r.ended_at
            FROM call_rooms r JOIN conversations c ON c.id=r.conversation_id JOIN users u ON u.id=r.caller_id
            """;

    public Optional<String> lockConversation(long conversation, long user) {
        return db.sql("""
                SELECT c.type FROM conversations c JOIN conversation_members m ON m.conversation_id=c.id
                WHERE c.id=? AND c.status='ACTIVE' AND m.user_id=? AND m.left_at IS NULL FOR UPDATE
                """).params(conversation, user).query(String.class).optional();
    }

    public Optional<Room> room(long id, boolean lock) {
        return db.sql(ROOM + " WHERE r.id=?" + (lock ? " FOR UPDATE OF r" : ""))
                .param(id).query(Room.class).optional();
    }

    public boolean direct(long conversation) {
        return db.sql("SELECT type FROM conversations WHERE id=?").param(conversation)
                .query(String.class).single().equals("DIRECT");
    }

    public Optional<Long> replay(long user, UUID clientId) {
        return db.sql("SELECT id FROM call_rooms WHERE caller_id=? AND client_id=?")
                .params(user, clientId.toString()).query(Long.class).optional();
    }

    public Optional<Long> live(long conversation) {
        return db.sql("SELECT id FROM call_rooms WHERE live_conversation=?")
                .param(conversation).query(Long.class).optional();
    }

    public Optional<Long> active(long user) {
        return db.sql("""
                SELECT r.id FROM call_room_members p JOIN call_rooms r ON p.room_id=r.id
                JOIN conversation_members m ON m.user_id=p.user_id AND m.conversation_id=r.conversation_id
                WHERE p.user_id=? AND m.left_at IS NULL AND r.ended_at IS NULL
                  AND (p.state='JOINED' OR (p.state='INVITED' AND r.created_at>UTC_TIMESTAMP(3)-INTERVAL 30 SECOND))
                ORDER BY (p.state='JOINED') DESC,r.id DESC LIMIT 1
                """).param(user).query(Long.class).optional();
    }

    public boolean busy(long user) {
        db.sql("SELECT id FROM users WHERE id=? FOR UPDATE").param(user).query(Long.class).single();
        return !db.sql("""
                SELECT user_id FROM active_calls WHERE user_id=?
                UNION ALL SELECT joined_user FROM call_room_members WHERE joined_user=?
                """).params(user,user).query(Long.class).list().isEmpty();
    }

    public long create(long chat, CurrentUser me, String media, UUID client) {
        var key = new GeneratedKeyHolder();
        db.sql("""
                INSERT INTO call_rooms(conversation_id,caller_id,client_id,media,created_at)
                VALUES (?,?,?,?,UTC_TIMESTAMP(3))
                """).params(chat, me.userId(), client.toString(), media).update(key, "id");
        long id = key.getKey().longValue();
        db.sql("""
                INSERT INTO call_room_members(room_id,user_id,state)
                SELECT ?,m.user_id,'INVITED' FROM conversation_members m JOIN users u ON m.user_id=u.id
                WHERE m.conversation_id=? AND m.left_at IS NULL AND u.status='ACTIVE'
                """).params(id, chat).update();
        if (!join(id, me)) throw new IllegalStateException("Cannot join newly created room");
        return id;
    }

    public List<Member> members(long id) {
        return db.sql("""
                SELECT p.user_id,u.display_name,u.avatar_file_id,
                       CASE WHEN p.state='INVITED' AND (r.ended_at IS NOT NULL OR
                            r.created_at<=UTC_TIMESTAMP(3)-INTERVAL 30 SECOND) THEN 'EXPIRED' ELSE p.state END AS state,
                       p.session_id,p.media_ready
                FROM call_room_members p JOIN users u ON u.id=p.user_id JOIN call_rooms r ON r.id=p.room_id
                JOIN conversation_members m ON m.user_id=p.user_id AND m.conversation_id=r.conversation_id
                WHERE p.room_id=? AND m.left_at IS NULL AND u.status='ACTIVE' ORDER BY p.user_id
                """).param(id).query(Member.class).list();
    }

    /** Recheck membership, current login and the invitation window after commit, in one query. */
    public List<String> alertTokens(long room, long target, boolean dismiss) {
        return db.sql("""
                SELECT DISTINCT d.fcm_token
                FROM call_rooms r JOIN call_room_members p ON p.room_id=r.id
                JOIN conversation_members m ON m.conversation_id=r.conversation_id AND m.user_id=p.user_id
                JOIN users u ON u.id=p.user_id AND u.status='ACTIVE'
                JOIN user_devices d ON d.user_id=p.user_id
                JOIN auth_sessions s ON s.id=d.session_id AND s.user_id=d.user_id
                WHERE r.id=? AND p.user_id<>r.caller_id AND m.left_at IS NULL
                  AND s.revoked_at IS NULL AND s.expires_at>UTC_TIMESTAMP(3)
                  AND r.created_at>UTC_TIMESTAMP(3)-INTERVAL 30 SECOND
                  AND (?=0 OR p.user_id=?)
                  AND (? OR (p.state='INVITED' AND r.ended_at IS NULL))
                """).params(room, target, target, dismiss).query(String.class).list();
    }

    public boolean join(long id, CurrentUser me) {
        return db.sql("""
                UPDATE call_room_members p JOIN call_rooms r ON r.id=p.room_id
                SET p.state='JOINED',p.session_id=?,p.last_seen=UTC_TIMESTAMP(3),p.media_ready=FALSE
                WHERE p.room_id=? AND p.user_id=? AND p.state='INVITED'
                  AND r.ended_at IS NULL AND r.created_at>UTC_TIMESTAMP(3)-INTERVAL 30 SECOND
                """).params(me.sessionId().toString(),id,me.userId()).update() == 1;
    }

    public void leave(long room, long user, boolean decline) {
        db.sql("UPDATE call_room_members SET state=?,session_id=NULL,media_ready=FALSE WHERE room_id=? AND user_id=?")
                .params(decline ? "DECLINED" : "LEFT", room, user).update();
    }

    public void ping(long id, long user, boolean ready) {
        db.sql("""
                UPDATE call_room_members SET last_seen=UTC_TIMESTAMP(3),media_ready=(media_ready OR ?)
                WHERE room_id=? AND user_id=? AND state='JOINED'
                """).params(ready,id,user).update();
    }

    public void connected(long id) {
        db.sql("UPDATE call_rooms SET status='CONNECTED',connected_at=UTC_TIMESTAMP(3) WHERE id=? AND connected_at IS NULL")
                .param(id).update();
    }

    public void finish(long id, String status) {
        db.sql("UPDATE call_rooms SET status=?,ended_at=UTC_TIMESTAMP(3) WHERE id=? AND ended_at IS NULL")
                .params(status,id).update();
        db.sql("UPDATE call_room_members SET state='LEFT',session_id=NULL WHERE room_id=? AND state='JOINED'")
                .param(id).update();
    }

    public List<Long> expired() {
        return db.sql("""
                SELECT r.id FROM call_rooms r WHERE r.ended_at IS NULL AND (
                  (r.status='RINGING' AND r.created_at < UTC_TIMESTAMP(3)-INTERVAL 30 SECOND)
                  OR EXISTS (SELECT 1 FROM call_room_members p LEFT JOIN conversation_members m
                    ON m.conversation_id=r.conversation_id AND m.user_id=p.user_id AND m.left_at IS NULL
                    WHERE p.room_id=r.id AND p.state='JOINED' AND
                    (p.last_seen < UTC_TIMESTAMP(3)-INTERVAL 35 SECOND OR m.user_id IS NULL)))
                LIMIT 100
                """).query(Long.class).list();
    }

    public int evict(long id) {
        return db.sql("""
                UPDATE call_room_members p JOIN call_rooms r ON p.room_id=r.id
                LEFT JOIN conversation_members m ON m.conversation_id=r.conversation_id
                    AND m.user_id=p.user_id AND m.left_at IS NULL
                SET p.state='LEFT',p.session_id=NULL,p.media_ready=FALSE
                WHERE p.room_id=? AND p.state='JOINED' AND
                    (p.last_seen < UTC_TIMESTAMP(3)-INTERVAL 35 SECOND OR m.user_id IS NULL)
                """).param(id).update();
    }

    // Direct and room IDs have separate sequences. The low bit distinguishes the two
    // without changing any message IDs, read markers or history cursors.
    public List<Entry> history(long user, long chat, ActivityCursor before, int limit) {
        return db.sql("""
                SELECT h.*,u.display_name AS caller_name FROM (
                  SELECT r.id*2+1 AS entry_id,r.caller_id,r.media,r.status,r.created_at,r.connected_at,r.ended_at
                  FROM call_rooms r JOIN call_room_members p ON p.room_id=r.id AND p.user_id=:me
                  WHERE r.conversation_id=:chat AND r.ended_at IS NOT NULL
                  UNION ALL
                  SELECT v.id*2,v.caller_id,'AUDIO',v.status,v.created_at,v.connected_at,v.ended_at
                  FROM direct_conversations d JOIN calls v
                  ON ((v.caller_id=d.user_low AND v.callee_id=d.user_high)
                    OR (v.caller_id=d.user_high AND v.callee_id=d.user_low))
                  WHERE d.conversation_id=:chat AND :me IN (d.user_low,d.user_high) AND v.ended_at IS NOT NULL
                ) h JOIN users u ON u.id=h.caller_id WHERE (h.created_at,h.entry_id)<(:stamp,:id)
                ORDER BY h.created_at DESC,h.entry_id DESC LIMIT :limit
                """).param("me",user).param("chat",chat).param("stamp",before.time()).param("id",before.id())
                .param("limit",limit).query((r,n) -> {
                    var connected = r.getObject("connected_at", LocalDateTime.class);
                    var ended = r.getObject("ended_at", LocalDateTime.class);
                    return new Entry(r.getString("entry_id"),r.getString("caller_id"),r.getString("caller_name"),r.getString("media"),
                            r.getString("status"),r.getObject("created_at",LocalDateTime.class).toInstant(ZoneOffset.UTC),
                            connected == null ? null : connected.toInstant(ZoneOffset.UTC), ended.toInstant(ZoneOffset.UTC),
                            connected == null ? 0 : Math.max(0,java.time.Duration.between(connected,ended).toSeconds()));
                }).list();
    }
}
