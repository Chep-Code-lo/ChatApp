package com.example.chatapp.group;

import com.example.chatapp.common.exception.ApiException;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ContactService {

    private final JdbcClient db;

    ContactService(JdbcClient db) {
        this.db = db;
    }

    List<Contact> search(long userId, String query) {
        String term = query.strip();
        if (term.isEmpty() || term.length() > 100) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_QUERY", "Nhập tên hoặc số điện thoại hợp lệ.");
        }
        String name = term.replace("!", "!!").replace("%", "!%").replace("_", "!_");
        String phone = term.replaceAll("[\\s().-]", "");
        if (phone.matches("0[0-9]{9}")) {
            phone = "+84" + phone.substring(1);
        }
        return db.sql("""
                SELECT id, display_name, avatar_file_id
                FROM users
                WHERE status = 'ACTIVE' AND id <> :user
                  AND (display_name LIKE :name ESCAPE '!' OR phone_number = :phone)
                ORDER BY display_name, id
                LIMIT 30
                """).param("user", userId).param("name", "%" + name + "%").param("phone", phone)
                .query(Contact.class).list();
    }

    List<Contact> friends(long userId) {
        return db.sql("""
                SELECT u.id, u.display_name, u.avatar_file_id
                FROM friendships f
                JOIN users u ON u.id = CASE WHEN f.user_low = :user THEN f.user_high ELSE f.user_low END
                WHERE (f.user_low = :user OR f.user_high = :user) AND u.status = 'ACTIVE'
                ORDER BY u.display_name, u.id
                """).param("user", userId).query(Contact.class).list();
    }

    List<Request> pending(long userId) {
        return db.sql("""
                SELECT id, sender_id, receiver_id, status
                FROM friend_requests
                WHERE (sender_id = :user OR receiver_id = :user) AND status = 'PENDING'
                ORDER BY id DESC
                """).param("user", userId).query(Request.class).list();
    }

    @Transactional
    public Request request(long sender, long receiver) {
        if (sender == receiver) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "SELF_REQUEST", "Không thể tự gửi lời mời kết bạn.");
        }
        lockActivePair(sender, receiver);
        if (db.sql("SELECT 1 FROM friendships WHERE user_low = :low AND user_high = :high")
                .param("low", Math.min(sender, receiver)).param("high", Math.max(sender, receiver))
                .query(Integer.class).optional().isPresent()) {
            throw new ApiException(HttpStatus.CONFLICT, "ALREADY_FRIENDS", "Hai người đã là bạn bè.");
        }
        String pair = Math.min(sender, receiver) + "-" + Math.max(sender, receiver);
        var pending = db.sql("""
                SELECT id, sender_id, receiver_id, status
                FROM friend_requests WHERE pending_pair = :pair FOR UPDATE
                """).param("pair", pair).query(Request.class).optional();
        if (pending.isPresent()) {
            if (pending.get().senderId() == sender) {
                return pending.get();
            }
            throw new ApiException(HttpStatus.CONFLICT, "INCOMING_REQUEST_EXISTS",
                    "Người này đã gửi lời mời kết bạn cho bạn.");
        }
        var key = new GeneratedKeyHolder();
        db.sql("INSERT INTO friend_requests (sender_id, receiver_id) VALUES (:sender, :receiver)")
                .param("sender", sender).param("receiver", receiver).update(key, "id");
        return new Request(key.getKey().longValue(), sender, receiver, Status.PENDING);
    }

    @Transactional
    public Request respond(long userId, long requestId, Action action) {
        Request original = findOwnRequest(userId, requestId);
        if (action == Action.CANCEL ? original.senderId() != userId : original.receiverId() != userId) {
            throw new ApiException(HttpStatus.FORBIDDEN, "REQUEST_ACTION_FORBIDDEN",
                    "Bạn không có quyền thực hiện thao tác này.");
        }
        lockActivePair(original.senderId(), original.receiverId());
        Request current = db.sql("""
                SELECT id, sender_id, receiver_id, status FROM friend_requests WHERE id = :id FOR UPDATE
                """).param("id", requestId).query(Request.class).optional().orElseThrow(ContactService::missingRequest);
        Status next = switch (action) {
            case ACCEPT -> Status.ACCEPTED;
            case REJECT -> Status.REJECTED;
            case CANCEL -> Status.CANCELLED;
        };
        if (current.status() == next) {
            return current;
        }
        if (current.status() != Status.PENDING) {
            throw new ApiException(HttpStatus.CONFLICT, "REQUEST_NOT_PENDING", "Lời mời đã được xử lý.");
        }
        if (next == Status.ACCEPTED) {
            db.sql("INSERT INTO friendships (user_low, user_high) VALUES (:low, :high)")
                    .param("low", Math.min(current.senderId(), current.receiverId()))
                    .param("high", Math.max(current.senderId(), current.receiverId())).update();
        }
        db.sql("UPDATE friend_requests SET status = :status, responded_at = CURRENT_TIMESTAMP(3) WHERE id = :id")
                .param("status", next.name()).param("id", requestId).update();
        return new Request(requestId, current.senderId(), current.receiverId(), next);
    }

    private Request findOwnRequest(long userId, long requestId) {
        return db.sql("""
                SELECT id, sender_id, receiver_id, status
                FROM friend_requests WHERE id = :id AND (sender_id = :user OR receiver_id = :user)
                """).param("id", requestId).param("user", userId).query(Request.class).optional()
                .orElseThrow(ContactService::missingRequest);
    }

    private void lockActivePair(long first, long second) {
        // Acquire user locks in the same order for either direction of a friend request.
        List<Long> ids = db.sql("""
                SELECT id FROM users WHERE id IN (:ids) AND status = 'ACTIVE' ORDER BY id FOR UPDATE
                """).param("ids", List.of(Math.min(first, second), Math.max(first, second))).query(Long.class).list();
        if (ids.size() != 2) {
            throw new ApiException(HttpStatus.NOT_FOUND, "CONTACT_NOT_FOUND", "Không tìm thấy người dùng.");
        }
    }

    private static ApiException missingRequest() {
        return new ApiException(HttpStatus.NOT_FOUND, "REQUEST_NOT_FOUND", "Không tìm thấy lời mời kết bạn.");
    }

    record Contact(long id, String displayName, Long avatarFileId) {}
    record Request(long id, long senderId, long receiverId, Status status) {}
    enum Action { ACCEPT, REJECT, CANCEL }
    enum Status { PENDING, ACCEPTED, REJECTED, CANCELLED }
}
