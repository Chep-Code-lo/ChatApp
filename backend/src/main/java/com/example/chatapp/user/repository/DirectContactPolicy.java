package com.example.chatapp.user.repository;

import com.example.chatapp.common.exception.ApiException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;

/** All checks run inside the outgoing operation's transaction. Group membership is independent. */
public final class DirectContactPolicy {
    private DirectContactPolicy() {}

    public static boolean blocked(JdbcClient jdbc, long me, long peer) {
        return !jdbc.sql("""
                SELECT blocker_id FROM user_blocks
                WHERE (blocker_id=? AND blocked_id=?) OR (blocker_id=? AND blocked_id=?)
                FOR SHARE
                """).params(me, peer, peer, me).query(Long.class).list().isEmpty();
    }

    public static void requireMessaging(JdbcClient jdbc, long me, long peer) {
        var users = jdbc.sql("""
                SELECT id FROM users WHERE id IN (?,?) AND status='ACTIVE' ORDER BY id FOR SHARE
                """).params(Math.min(me, peer), Math.max(me, peer)).query(Long.class).list();
        if (users.size() != 2 || blocked(jdbc, me, peer)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Không thể liên lạc với tài khoản này.");
        }
    }
}
