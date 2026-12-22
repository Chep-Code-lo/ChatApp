package com.example.chatapp.ai.provider;

import com.example.chatapp.ai.provider.AiQuota.Usage;
import java.time.LocalDate;
import java.util.function.UnaryOperator;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class MySqlAiUsage implements AiQuota.Store {
    private final JdbcClient db;

    MySqlAiUsage(JdbcClient db) { this.db = db; }

    // Lock in the same order on every instance. Never hold either row over provider I/O.
    @Override
    @Transactional
    public void update(LocalDate day, long user, UnaryOperator<Usage> global, UnaryOperator<Usage> account) {
        updateRow(day, 0, global);
        updateRow(day, user, account);
    }

    private void updateRow(LocalDate day, long id, UnaryOperator<Usage> change) {
        db.sql("""
                INSERT INTO ai_daily_usage(usage_day, account_id) VALUES (?,?)
                ON DUPLICATE KEY UPDATE account_id=account_id
                """).params(day, id).update();
        Usage current = db.sql("""
                SELECT requests, minute_no, minute_requests, tokens FROM ai_daily_usage
                WHERE usage_day=? AND account_id=? FOR UPDATE
                """).params(day, id).query((rs, row) ->
                new Usage(rs.getInt(1), rs.getInt(2), rs.getInt(3), rs.getLong(4))).single();
        Usage next = change.apply(current);
        db.sql("""
                UPDATE ai_daily_usage SET requests=?, minute_no=?, minute_requests=?, tokens=?
                WHERE usage_day=? AND account_id=?
                """).params(next.requests(), next.minute(), next.minuteRequests(), next.tokens(), day, id).update();
    }

    @Scheduled(cron = "0 15 2 * * *", zone = "UTC")
    public void prune() {
        db.sql("DELETE FROM ai_daily_usage WHERE usage_day < UTC_DATE() - INTERVAL 7 DAY").update();
    }
}
