package com.example.chatapp.group.repository;

import com.example.chatapp.group.dto.ContactDtos.Contact;
import com.example.chatapp.group.dto.ContactDtos.Person;
import java.util.Collection;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class GroupReferenceRepository {
    private final JdbcClient db;

    public GroupReferenceRepository(JdbcClient db) {
        this.db = db;
    }

    public List<Long> lockJoinedGroups(long userId) {
        return db.sql("""
                SELECT c.id FROM conversations c JOIN conversation_members m ON m.conversation_id=c.id
                WHERE m.user_id=? AND m.left_at IS NULL AND c.type='GROUP' AND c.status='ACTIVE'
                ORDER BY c.id FOR UPDATE OF c, m
                """).param(userId).query(Long.class).list();
    }

    public boolean lockActiveUser(long userId) {
        return db.sql("SELECT id FROM users WHERE id=? AND status='ACTIVE' FOR UPDATE")
                .param(userId).query(Long.class).optional().isPresent();
    }

    // All friend-request transitions and removals lock the same pair in primary-key order.
    public List<Person> lockActivePair(long first, long second) {
        return db.sql("""
                SELECT id AS user_id, display_name, avatar_file_id FROM users
                WHERE id IN (:ids) AND status = 'ACTIVE' ORDER BY id FOR UPDATE
                """).param("ids", List.of(Math.min(first, second), Math.max(first, second)))
                .query(Person.class).list();
    }

    public List<Contact> searchByPhone(long userId, String phone, long after, int limit) {
        return db.sql("""
                SELECT u.id AS user_id, u.display_name, u.avatar_file_id,
                       CASE WHEN f.user_low IS NOT NULL THEN 'FRIEND'
                            WHEN r.sender_id = :me THEN 'REQUEST_SENT'
                            WHEN r.receiver_id = :me THEN 'REQUEST_RECEIVED'
                            ELSE 'NONE' END AS relationship
                FROM users u
                LEFT JOIN friendships f ON f.user_low = LEAST(:me, u.id) AND f.user_high = GREATEST(:me, u.id)
                LEFT JOIN friend_requests r ON r.pending_pair = CONCAT(LEAST(:me, u.id), '-', GREATEST(:me, u.id))
                WHERE u.id > :after AND u.id <> :me AND u.status = 'ACTIVE'
                  AND u.phone_number = :phone
                ORDER BY u.id LIMIT :limit
                """).param("me", userId).param("phone", phone)
                .param("after", after).param("limit", limit).query(Contact.class).list();
    }

    public List<Contact> friends(long userId, String keyword, long after, int limit) {
        return db.sql("""
                SELECT u.id AS user_id, u.display_name, u.avatar_file_id, 'FRIEND' AS relationship
                FROM friendships f
                JOIN users u ON u.id = CASE WHEN f.user_low = :me THEN f.user_high ELSE f.user_low END
                WHERE (f.user_low = :me OR f.user_high = :me) AND u.status = 'ACTIVE'
                  AND u.id > :after AND u.display_name LIKE :name ESCAPE '!'
                ORDER BY u.id LIMIT :limit
                """).param("me", userId).param("name", pattern(keyword)).param("after", after)
                .param("limit", limit).query(Contact.class).list();
    }

    private static String pattern(String keyword) {
        return "%" + keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    public boolean areFriends(long first, long second) {
        return db.sql("SELECT 1 FROM friendships WHERE user_low = :low AND user_high = :high FOR SHARE")
                .param("low", Math.min(first, second)).param("high", Math.max(first, second))
                .query(Integer.class).optional().isPresent();
    }

    public void addFriendship(long first, long second) {
        db.sql("INSERT INTO friendships (user_low, user_high) VALUES (:low, :high)")
                .param("low", Math.min(first, second)).param("high", Math.max(first, second)).update();
    }

    public boolean removeFriendship(long first, long second) {
        return db.sql("DELETE FROM friendships WHERE user_low = :low AND user_high = :high")
                .param("low", Math.min(first, second)).param("high", Math.max(first, second)).update() == 1;
    }

    // Hold shared locks until group creation/addition commits, including against concurrent unfriend.
    public long countActiveFriends(long userId, Collection<Long> ids) {
        return db.sql("""
                SELECT u.id FROM users u JOIN friendships f
                  ON f.user_low = LEAST(:me, u.id) AND f.user_high = GREATEST(:me, u.id)
                WHERE u.id IN (:ids) AND u.status = 'ACTIVE' ORDER BY u.id FOR SHARE
                """).param("me", userId).param("ids", ids).query(Long.class).list().size();
    }
}
