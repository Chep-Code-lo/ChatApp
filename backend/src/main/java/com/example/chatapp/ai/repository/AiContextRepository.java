package com.example.chatapp.ai.repository;

import com.example.chatapp.chat.service.ChatCursor;
import com.example.chatapp.common.exception.ApiException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** Narrow projections only. Never keep a transaction open across an inference call. */
@Repository
public class AiContextRepository {
    public record Prefs(boolean enabled, boolean shareContent, String language, long revision) {}
    public record Line(long id, long conversationId, long senderId, String senderName,
                       String text, Instant createdAt, Long replyToId, long revision) {
        public Line(long id, long conversationId, long senderId, String senderName,
                    String text, Instant createdAt, Long replyToId) {
            this(id, conversationId, senderId, senderName, text, createdAt, replyToId, 0);
        }
    }
    public record Window(List<Line> lines, boolean truncated) {
        public Window { lines = List.copyOf(lines); }
    }

    private static final String MEMBER = """
            JOIN conversation_members me ON me.conversation_id=c.id AND me.user_id=:user AND me.left_at IS NULL
            JOIN users viewer ON viewer.id=me.user_id AND viewer.status='ACTIVE'
            LEFT JOIN direct_conversations d ON d.conversation_id=c.id
            """;
    private static final String ACTIVE = """
             AND c.status='ACTIVE'
             AND (c.type='GROUP' OR (me.user_id IN (d.user_low,d.user_high)
                 AND NOT EXISTS (SELECT 1 FROM user_blocks b WHERE
                    (b.blocker_id=d.user_low AND b.blocked_id=d.user_high)
                    OR (b.blocker_id=d.user_high AND b.blocked_id=d.user_low))))
            """;
    private static final String FIELDS = """
            m.id, m.conversation_id, m.sender_id, u.display_name, m.original_text, m.created_at, m.reply_to_id,
            """;
    private static final String SOURCE = """
             JOIN conversations c ON c.id=m.conversation_id
             JOIN users u ON u.id=m.sender_id
            """ + MEMBER;
    private static final String EXTERNAL = """
             JOIN ai_user_preferences actor ON actor.user_id=:user AND actor.enabled=1
             JOIN ai_user_preferences author ON author.user_id=m.sender_id
                     AND author.share_content=1
             JOIN conversation_members author_member ON author_member.conversation_id=c.id
                     AND author_member.user_id=m.sender_id AND author_member.left_at IS NULL
            """;
    // A forwarded copy cannot prove permission from the original author.
    private static final String FILTER = """
             AND m.forwarded_from_message_id IS NULL AND u.status='ACTIVE'
             AND NOT EXISTS (SELECT 1 FROM user_blocks b WHERE b.blocker_id=:user AND b.blocked_id=m.sender_id)
             AND NOT EXISTS (SELECT 1 FROM user_blocks b WHERE b.blocker_id=m.sender_id AND b.blocked_id=:user)
            """;
    private static final String VISIBLE = " WHERE m.type='TEXT' " + ACTIVE;
    private static final String AUTHORIZED = SOURCE + EXTERNAL + VISIBLE + FILTER;
    private static final String BASE = "SELECT " + FIELDS + " author.revision FROM messages m " + AUTHORIZED;
    // The optimizer can start at author_member and sort the entire group by id. For recent
    // windows drive the join from the (conversation_id,id) range and stop once LIMIT is met.
    private static final String ORDERED = "SELECT /*+ JOIN_PREFIX(m) */ " + FIELDS
            + " author.revision FROM messages m FORCE INDEX (uq_message_conv_id) " + AUTHORIZED;
    private static final String RELATED = """
             AND (m.sender_id=:user OR EXISTS (
                 SELECT 1 FROM messages parent WHERE parent.id=m.reply_to_id
                 AND parent.conversation_id=m.conversation_id AND parent.sender_id=:user)
                 OR LOCATE(CONCAT('@',viewer.display_name),m.original_text)>0)
            """;
    private static final String LATEST = " ORDER BY m.id DESC LIMIT :limit";
    private final JdbcClient jdbc;
    private final ChatCursor cursors;

    public AiContextRepository(JdbcClient jdbc, ChatCursor cursors) {
        this.jdbc = jdbc;
        this.cursors = cursors;
    }

    public Prefs preferences(long user) {
        return jdbc.sql("SELECT enabled,share_content,language,revision FROM ai_user_preferences WHERE user_id=?")
                .param(user).query((rs, i) -> new Prefs(rs.getBoolean(1), rs.getBoolean(2),
                        rs.getString(3), rs.getLong(4))).optional().orElse(new Prefs(false, false, "vi", 0));
    }

    @Transactional
    public Prefs save(long user, boolean enabled, boolean shareContent, String language, long expectedRevision) {
        if (expectedRevision == 0) {
            try {
                int inserted = jdbc.sql("""
                        INSERT INTO ai_user_preferences(user_id,enabled,share_content,language)
                        SELECT ?,?,?,code FROM languages WHERE code=?
                        """).params(user, enabled, shareContent, language).update();
                if (inserted == 0) throw new ApiException(HttpStatus.BAD_REQUEST, "AI_UNSUPPORTED_LANGUAGE",
                        "Ngôn ngữ không được hỗ trợ.");
            } catch (org.springframework.dao.DuplicateKeyException concurrentInsert) {
                throw staleSettings();
            }
        } else {
            int updated = jdbc.sql("""
                    UPDATE ai_user_preferences SET enabled=?,share_content=?,language=?,revision=revision+1
                    WHERE user_id=? AND revision=?
                    """).params(enabled, shareContent, language, user, expectedRevision).update();
            if (updated != 1) throw staleSettings();
        }
        return preferences(user);
    }

    private static ApiException staleSettings() {
        return new ApiException(HttpStatus.CONFLICT, "AI_SETTINGS_CHANGED", "Cài đặt đã thay đổi. Hãy tải lại.");
    }

    public Window recent(long user, long chat, Long anchor, int limit) {
        String range = anchor == null ? "" : " AND m.id<=:anchor";
        var query = context(user, chat, range + LATEST).param("limit", limit + 1);
        if (anchor != null) query.param("anchor", anchor);
        var rows = query.query(this::line).list();
        if (anchor != null && (rows.isEmpty() || rows.getFirst().id() != anchor)) {
            checkAccess(user, chat);
            boolean inChat = jdbc.sql("SELECT id FROM messages WHERE id=? AND conversation_id=?")
                    .params(anchor, chat).query(Long.class).optional().isPresent();
            if (!inChat) throw denied();
            // Consent of the caller has passed. Do not disclose another member's settings
            // or silently reply to an earlier message when this one is excluded.
            return new Window(List.of(), false);
        }
        return window(user, chat, rows, limit);
    }

    public Window summary(long user, long chat, String scope, Instant start, Instant end,
                          String unreadToken, int limit) {
        String filter = switch (scope) {
            case "LAST_N" -> "";
            case "TODAY", "DATE_RANGE" -> " AND m.created_at>=:start AND m.created_at<:end";
            case "RELATED_TO_ME" -> RELATED;
            case "UNREAD" -> """
                     AND m.id>:after AND m.id<=:through AND m.sender_id<>:user AND m.created_at>=me.joined_at
                    """;
            default -> throw invalid();
        };
        var query = context(user, chat, filter + LATEST);
        if ("UNREAD".equals(scope)) {
            if (unreadToken == null || unreadToken.isBlank()) {
                var current = context(user, chat, """
                         AND me.unread_count>0 AND m.id>COALESCE(me.last_read_message_id,0)
                         AND m.sender_id<>:user AND m.created_at>=me.joined_at
                        """ + LATEST).param("limit", limit + 1);
                return window(user, chat, current.query(this::line).list(), limit);
            }
            var bounds = cursors.verifyUnread(user, chat, unreadToken);
            limit = (int) Math.min(limit, bounds.count());
            query.param("after", bounds.after()).param("through", bounds.through());
        } else if ("TODAY".equals(scope) || "DATE_RANGE".equals(scope)) {
            if (start == null || end == null || !start.isBefore(end)) throw invalid();
            query.param("start", utc(start)).param("end", utc(end));
        }
        return window(user, chat, query.param("limit", limit + 1).query(this::line).list(), limit);
    }

    public Window search(long user, long chat, String question, int topK) {
        var plan = ChatSearch.parse(question, Instant.now());
        int candidates = Math.min(128, Math.max(24, topK * 5));
        String bounds = (plan.day() == null ? "" : " AND m.created_at>=:start AND m.created_at<:end")
                + (plan.personal() ? RELATED : "");
        String match = "MATCH(m.original_text) AGAINST(:terms IN NATURAL LANGUAGE MODE)";
        List<Line> rows = List.of();
        if (!plan.terms().isEmpty()) {
            var query = context(user, chat, bounds + " AND " + match + " ORDER BY " + match
                    + " DESC,m.id DESC LIMIT :limit").param("terms", plan.fullText())
                    .param("limit", candidates);
            bindDay(query, plan);
            rows = plan.rank(query.query(this::line).list());
        }
        // ngram can drop stopwords, short tokens and punctuation. Only inspect a bounded recent window.
        if (rows.isEmpty() && (!plan.terms().isEmpty() || plan.day() != null || plan.personal())) {
            var query = context(user, chat, bounds + LATEST).param("limit", candidates);
            bindDay(query, plan);
            rows = plan.rank(query.query(this::line).list());
        }
        if (rows.isEmpty()) checkAccess(user, chat);
        return new Window(rows.stream().limit(topK).sorted(java.util.Comparator.comparingLong(Line::id)).toList(),
                rows.size() > topK);
    }

    private static void bindDay(JdbcClient.StatementSpec query, ChatSearch plan) {
        if (plan.day() == null) return;
        query.param("start", utc(plan.day())).param("end", utc(plan.day().plusSeconds(86_400)));
    }

    public Line message(long user, long messageId, boolean external) {
        String source = external ? BASE : "SELECT " + FIELDS + " 0 AS revision FROM messages m " + SOURCE + VISIBLE;
        var row = jdbc.sql(source + " AND m.id=:message").param("message", messageId).param("user", user)
                .query(this::line).optional();
        if (row.isPresent()) return row.get();
        if (external) {
            message(user, messageId, false);
            throw consent();
        }
        throw denied();
    }

    /** One round trip for the entire batch, including permission, revision and content checks. */
    public void recheck(long user, long chat, List<Line> lines, long revision) {
        if (lines.isEmpty()) throw changed();
        var ids = lines.stream().map(Line::id).toList();
        var current = context(user, chat, " AND m.id IN (:ids) AND actor.revision=:revision")
                .param("ids", ids).param("revision", revision).query(this::line).list();
        if (current.size() != lines.size() || !new HashSet<>(current).containsAll(lines)) {
            checkAccess(user, chat);
            throw changed();
        }
    }

    private Window window(long user, long chat, List<Line> rows, int limit) {
        if (rows.isEmpty()) checkAccess(user, chat);
        return new Window(rows.subList(0, Math.min(limit, rows.size())).reversed(), rows.size() > limit);
    }

    private void checkAccess(long user, long chat) {
        Boolean enabled = jdbc.sql("SELECT COALESCE(actor.enabled,0) FROM conversations c " + MEMBER
                + " LEFT JOIN ai_user_preferences actor ON actor.user_id=:user WHERE c.id=:chat " + ACTIVE)
                .param("user", user).param("chat", chat).query(Boolean.class).optional().orElseThrow(AiContextRepository::denied);
        if (!enabled) throw consent();
    }

    private JdbcClient.StatementSpec context(long user, long chat, String filter) {
        String query = filter.endsWith(LATEST) ? ORDERED : BASE;
        return jdbc.sql(query + " AND m.conversation_id=:chat" + filter).param("user", user).param("chat", chat);
    }

    private Line line(ResultSet rs, int row) throws SQLException {
        return new Line(rs.getLong("id"), rs.getLong("conversation_id"), rs.getLong("sender_id"),
                rs.getString("display_name"), rs.getString("original_text"),
                rs.getObject("created_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                rs.getObject("reply_to_id", Long.class), rs.getLong("revision"));
    }

    private static LocalDateTime utc(Instant value) {
        return LocalDateTime.ofInstant(value, ZoneOffset.UTC);
    }

    private static ApiException denied() {
        return new ApiException(HttpStatus.FORBIDDEN, "AI_ACCESS_DENIED", "Không thể đọc nội dung này.");
    }

    private static ApiException consent() {
        return new ApiException(HttpStatus.FORBIDDEN, "AI_CONSENT_REQUIRED", "Nội dung chưa được phép xử lý bằng AI.");
    }

    private static ApiException changed() {
        return new ApiException(HttpStatus.CONFLICT, "AI_SOURCE_CHANGED", "Nội dung hoặc quyền truy cập đã thay đổi.");
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Phạm vi tóm tắt không hợp lệ.");
    }
}
