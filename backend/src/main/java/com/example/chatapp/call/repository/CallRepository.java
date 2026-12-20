package com.example.chatapp.call.repository;

import com.example.chatapp.user.repository.DirectContactPolicy;
import com.example.chatapp.common.security.CurrentUser;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class CallRepository {
    private final JdbcClient jdbc;
    public record Call(long id, long callerId, long calleeId, String status, String callerSessionId,
                       String acceptedSessionId, String callerMediaState, String calleeMediaState,
                       String endReason, LocalDateTime createdAt, LocalDateTime ringExpiresAt,
                       LocalDateTime setupDeadlineAt, LocalDateTime controlLostAt, LocalDateTime serverNow) {
        public boolean live() {
            return status.equals("ACCEPTED") || status.equals("CONNECTED");
        }
        public CurrentUser caller() {
            return new CurrentUser(callerId, UUID.fromString(callerSessionId));
        }
        public CurrentUser callee() {
            return new CurrentUser(calleeId, UUID.fromString(acceptedSessionId));
        }
        public boolean selected(CurrentUser user) {
            String session = user.sessionId().toString();
            return (callerId == user.userId() && session.equals(callerSessionId))
                    || (calleeId == user.userId() && session.equals(acceptedSessionId));
        }
        public String timeout() {
            if (status.equals("RINGING") && !ringExpiresAt.isAfter(serverNow)) return "TIMEOUT";
            if (!live()) return null;
            if (controlLostAt != null && !controlLostAt.plusSeconds(30).isAfter(serverNow)
                    && (!status.equals("ACCEPTED") || controlLostAt.plusSeconds(30).isBefore(setupDeadlineAt))) {
                return "DISCONNECTED";
            }
            if (status.equals("ACCEPTED") && !setupDeadlineAt.isAfter(serverNow)) return "CONNECTION_FAILED";
            return null;
        }
    }

    public record Caller(String userId, String displayName, String avatarFileId) {}
    private static final String SELECT = "SELECT c.*, UTC_TIMESTAMP(3) AS server_now FROM calls c ";

    public boolean lockUsers(long a, long b) {
        return jdbc.sql("SELECT id FROM users WHERE id IN (?,?) AND status='ACTIVE' ORDER BY id FOR UPDATE")
                .params(Math.min(a,b), Math.max(a,b)).query(Long.class).list().size() == 2;
    }

    public boolean friends(long a, long b) {
        if (DirectContactPolicy.blocked(jdbc, a, b)) return false;
        return jdbc.sql("SELECT 1 FROM friendships WHERE user_low=? AND user_high=? FOR SHARE")
                .params(Math.min(a,b), Math.max(a,b)).query(Integer.class).optional().isPresent();
    }

    public Optional<Call> replay(long caller, String key) {
        return jdbc.sql(SELECT + "WHERE caller_id=? AND client_call_id=? FOR UPDATE")
                .params(caller, key).query(Call.class).optional();
    }

    public List<Long> busy(long a, long b) {
        return jdbc.sql("SELECT user_id FROM active_calls WHERE user_id IN (?,?) "
                        + "UNION SELECT joined_user FROM call_room_members WHERE joined_user IN (?,?)")
                .params(a,b,a,b).query(Long.class).list();
    }

    public long create(CurrentUser caller, long callee, String key) {
        var generated = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO calls(caller_id, callee_id, client_call_id, caller_session_id, ring_expires_at)
                VALUES (?,?,?,?,UTC_TIMESTAMP(3) + INTERVAL 30 SECOND)
                """).params(caller.userId(), callee, key, caller.sessionId().toString()).update(generated);
        long id = generated.getKey().longValue();
        jdbc.sql("INSERT INTO active_calls(user_id,call_id) VALUES (?,?),(?,?)")
                .params(Math.min(caller.userId(),callee), id, Math.max(caller.userId(),callee), id).update();
        return id;
    }

    public Caller caller(long id) {
        return jdbc.sql("SELECT id AS user_id,display_name,avatar_file_id FROM users WHERE id=?")
                .param(id).query(Caller.class).single();
    }

    public Optional<Call> find(long id, long participant, boolean lock) {
        return jdbc.sql(SELECT + "WHERE id=? AND ? IN (caller_id,callee_id)" + (lock ? " FOR UPDATE" : ""))
                .params(id, participant).query(Call.class).optional();
    }

    public void accept(long id, UUID session) {
        jdbc.sql("""
                UPDATE calls SET status='ACCEPTED',accepted_session_id=?,accepted_at=UTC_TIMESTAMP(3),
                    setup_deadline_at=UTC_TIMESTAMP(3)+INTERVAL 30 SECOND WHERE id=?
                """).params(session.toString(),id).update();
    }

    public void report(long id, boolean caller, String state, boolean both) {
        String side = caller ? "caller_media_state" : "callee_media_state";
        String transition = both ? ",status='CONNECTED',connected_at=UTC_TIMESTAMP(3)" : "";
        jdbc.sql("UPDATE calls SET " + side + "=?" + transition + " WHERE id=?").params(state,id).update();
    }

    public void finish(long id, String status, String reason) {
        // trg_call_release_active releases both busy rows in this transaction.
        jdbc.sql("UPDATE calls SET status=?,end_reason=?,ended_at=UTC_TIMESTAMP(3) WHERE id=?")
                .params(status,reason,id).update();
    }

    public List<Call> due() {
        return jdbc.sql(SELECT + """
                WHERE (status='RINGING' AND ring_expires_at<=UTC_TIMESTAMP(3))
                   OR (status='ACCEPTED' AND setup_deadline_at<=UTC_TIMESTAMP(3))
                   OR (status IN ('ACCEPTED','CONNECTED') AND control_lost_at<=UTC_TIMESTAMP(3)-INTERVAL 30 SECOND)
                LIMIT 100 FOR UPDATE SKIP LOCKED
                """).query(Call.class).list();
    }

    public List<Call> liveAtStartup() {
        return jdbc.sql(SELECT + "WHERE status IN ('ACCEPTED','CONNECTED') ORDER BY id FOR UPDATE")
                .query(Call.class).list();
    }

    public Optional<Call> active(long user) {
        return jdbc.sql(SELECT + """
                WHERE id=(SELECT call_id FROM active_calls WHERE user_id=?)
                  AND status IN ('ACCEPTED','CONNECTED') FOR UPDATE
                """).param(user).query(Call.class).optional();
    }

    public void control(long id, boolean connected) {
        jdbc.sql("UPDATE calls SET control_lost_at=" + (connected ? "NULL" : "COALESCE(control_lost_at,UTC_TIMESTAMP(3))")
                + " WHERE id=?").param(id).update();
    }

    public List<String> tokens(long user) {
        return jdbc.sql("""
                SELECT DISTINCT d.fcm_token FROM user_devices d JOIN auth_sessions s ON s.id=d.session_id
                JOIN users u ON u.id=d.user_id AND u.status='ACTIVE'
                WHERE d.user_id=? AND s.user_id=d.user_id AND s.revoked_at IS NULL AND s.expires_at>UTC_TIMESTAMP(3)
                """).param(user).query(String.class).list();
    }
}
