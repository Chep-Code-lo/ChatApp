package com.example.chatapp.chat.repository;

import com.example.chatapp.chat.dto.DirectCallDto.Call;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class DirectCallRepository {
    private final JdbcClient jdbc;

    public DirectCallRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Optional<Call> call(long id, long user) {
        return jdbc.sql("SELECT * FROM calls WHERE id = :id AND :user IN (caller_id, callee_id)")
                .param("id", id).param("user", user).query((row, index) -> map(row)).optional();
    }

    public List<Call> history(long me, long peer, long before, int limit) {
        return jdbc.sql("""
                SELECT * FROM calls WHERE id < :before AND
                    ((caller_id = :me AND callee_id = :peer) OR (caller_id = :peer AND callee_id = :me))
                ORDER BY id DESC LIMIT :limit
                """).param("me", me).param("peer", peer).param("before", before).param("limit", limit)
                .query((row, index) -> map(row)).list();
    }

    public Optional<Call> active(long user) {
        return jdbc.sql("""
                SELECT c.* FROM active_calls a JOIN calls c ON c.id = a.call_id WHERE a.user_id = :user
                """).param("user", user).query((row, index) -> map(row)).optional();
    }

    private static Call map(ResultSet row) throws SQLException {
        var created = row.getObject("created_at", LocalDateTime.class);
        var connected = row.getObject("connected_at", LocalDateTime.class);
        var ended = row.getObject("ended_at", LocalDateTime.class);
        long duration = connected == null || ended == null ? 0 : Math.max(0, ChronoUnit.SECONDS.between(connected, ended));
        return new Call(row.getLong("id"), row.getLong("caller_id"), row.getLong("callee_id"),
                row.getString("status"), row.getString("end_reason"), created, connected, ended, duration);
    }
}
