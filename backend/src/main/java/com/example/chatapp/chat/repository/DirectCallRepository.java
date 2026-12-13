package com.example.chatapp.chat.repository;

import com.example.chatapp.chat.dto.DirectCallDto.Call;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class DirectCallRepository {
    public record Control(Call call, String callerSession, String calleeSession,
                          String callerMedia, String calleeMedia) {}

    private final JdbcClient jdbc;

    public DirectCallRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Control> replay(long caller, String client) {
        return jdbc.sql("SELECT * FROM calls WHERE caller_id = :caller AND client_call_id = :client")
                .param("caller", caller).param("client", client).query((row, index) -> control(row)).optional();
    }

    public boolean busy(long caller, long callee) {
        return jdbc.sql("SELECT COUNT(*) FROM active_calls WHERE user_id IN (:caller, :callee)")
                .param("caller", caller).param("callee", callee).query(Long.class).single() > 0;
    }

    public long start(long caller, long callee, String client, String session) {
        var keys = new GeneratedKeyHolder();
        jdbc.sql("""
                INSERT INTO calls (caller_id, callee_id, client_call_id, caller_session_id, ring_expires_at)
                VALUES (:caller, :callee, :client, :session, UTC_TIMESTAMP(3) + INTERVAL 30 SECOND)
                """).param("caller", caller).param("callee", callee).param("client", client).param("session", session)
                .update(keys);
        long id = keys.getKey().longValue();
        jdbc.sql("INSERT INTO active_calls (user_id, call_id) VALUES (:low, :id), (:high, :id)")
                .param("low", Math.min(caller, callee)).param("high", Math.max(caller, callee)).param("id", id).update();
        return id;
    }

    public Optional<Control> call(long id, long user, boolean lock) {
        return jdbc.sql("SELECT * FROM calls WHERE id = :id AND :user IN (caller_id, callee_id)"
                        + (lock ? " FOR UPDATE" : ""))
                .param("id", id).param("user", user).query((row, index) -> control(row)).optional();
    }

    public List<Call> history(long me, long peer, long before, int limit) {
        return jdbc.sql("""
                SELECT * FROM calls WHERE id < :before AND
                    ((caller_id = :me AND callee_id = :peer) OR (caller_id = :peer AND callee_id = :me))
                ORDER BY id DESC LIMIT :limit
                """).param("me", me).param("peer", peer).param("before", before).param("limit", limit)
                .query((row, index) -> control(row).call()).list();
    }

    public Optional<Call> active(long user) {
        return jdbc.sql("""
                SELECT c.* FROM active_calls a JOIN calls c ON c.id = a.call_id WHERE a.user_id = :user
                """).param("user", user).query((row, index) -> control(row).call()).optional();
    }

    public void accept(long id, String session) {
        jdbc.sql("""
                UPDATE calls SET status = 'ACCEPTED', accepted_session_id = :session,
                    accepted_at = UTC_TIMESTAMP(3), setup_deadline_at = UTC_TIMESTAMP(3) + INTERVAL 30 SECOND
                WHERE id = :id
                """).param("id", id).param("session", session).update();
    }

    public void mediaConnected(long id, boolean caller, boolean both) {
        String column = caller ? "caller_media_state" : "callee_media_state";
        String transition = both ? ", status = 'CONNECTED', connected_at = UTC_TIMESTAMP(3)" : "";
        jdbc.sql("UPDATE calls SET " + column + " = 'CONNECTED'" + transition + " WHERE id = :id")
                .param("id", id).update();
    }

    public void end(long id, String status, String reason) {
        jdbc.sql("UPDATE calls SET status = :status, end_reason = :reason, ended_at = UTC_TIMESTAMP(3) WHERE id = :id")
                .param("id", id).param("status", status).param("reason", reason).update();
    }

    public boolean expired(long id) {
        return jdbc.sql("""
                SELECT COUNT(*) FROM calls WHERE id = :id AND (
                    (status = 'RINGING' AND ring_expires_at <= UTC_TIMESTAMP(3))
                    OR (status = 'ACCEPTED' AND setup_deadline_at <= UTC_TIMESTAMP(3))
                    OR (status IN ('ACCEPTED','CONNECTED') AND control_lost_at <= UTC_TIMESTAMP(3) - INTERVAL 30 SECOND)
                )
                """).param("id", id).query(Long.class).single() > 0;
    }

    public List<Control> expiredCalls() {
        return jdbc.sql("""
                SELECT * FROM calls WHERE
                    (status = 'RINGING' AND ring_expires_at <= UTC_TIMESTAMP(3))
                    OR (status = 'ACCEPTED' AND setup_deadline_at <= UTC_TIMESTAMP(3))
                    OR (status IN ('ACCEPTED','CONNECTED') AND control_lost_at <= UTC_TIMESTAMP(3) - INTERVAL 30 SECOND)
                ORDER BY id LIMIT 50 FOR UPDATE SKIP LOCKED
                """).query((row, index) -> control(row)).list();
    }

    public void control(long user, String session, boolean available) {
        if (!available) {
            jdbc.sql("""
                    UPDATE calls SET control_lost_at = COALESCE(control_lost_at, UTC_TIMESTAMP(3)) WHERE
                        status IN ('ACCEPTED','CONNECTED') AND ((caller_id = :user AND caller_session_id = :session)
                            OR (callee_id = :user AND accepted_session_id = :session))
                    """).param("user", user).param("session", session).update();
        }
    }

    public void restore(long id) {
        jdbc.sql("UPDATE calls SET control_lost_at = NULL WHERE id = :id").param("id", id).update();
    }

    private static Control control(ResultSet row) throws SQLException {
        var created = row.getObject("created_at", LocalDateTime.class);
        var connected = row.getObject("connected_at", LocalDateTime.class);
        var ended = row.getObject("ended_at", LocalDateTime.class);
        long duration = connected == null || ended == null ? 0 : Math.max(0, ChronoUnit.SECONDS.between(connected, ended));
        var call = new Call(row.getLong("id"), row.getLong("caller_id"), row.getLong("callee_id"),
                row.getString("status"), row.getString("end_reason"), created, connected, ended, duration);
        return new Control(call, row.getString("caller_session_id"), row.getString("accepted_session_id"),
                row.getString("caller_media_state"), row.getString("callee_media_state"));
    }
}
