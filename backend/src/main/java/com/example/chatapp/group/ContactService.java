package com.example.chatapp.group;

import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.group.dto.ContactDtos.Contact;
import com.example.chatapp.group.dto.ContactDtos.Person;
import com.example.chatapp.group.dto.ContactDtos.Request;
import com.example.chatapp.group.dto.ContactDtos.Status;
import com.example.chatapp.group.dto.GroupEventDtos.FriendRemoved;
import com.example.chatapp.group.dto.GroupEventDtos.RequestCreated;
import com.example.chatapp.group.dto.GroupEventDtos.RequestUpdated;
import com.example.chatapp.group.repository.FriendRequestRepository;
import com.example.chatapp.group.repository.GroupReferenceRepository;
import java.util.List;
import java.util.Set;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class ContactService {
    private final GroupReferenceRepository contacts;
    private final FriendRequestRepository requests;
    private final GroupEvents events;

    ContactService(GroupReferenceRepository contacts, FriendRequestRepository requests, GroupEvents events) {
        this.contacts = contacts;
        this.requests = requests;
        this.events = events;
    }

    CursorPage<Contact> search(long userId, String keyword, String cursor, int limit) {
        String phone = keyword(keyword).replaceAll("[ ().-]", "");
        if (phone.matches("0[1-9][0-9]{8,9}")) phone = "+84" + phone.substring(1);
        if (!phone.matches("[+][1-9][0-9]{7,14}")) throw invalid("Số điện thoại không hợp lệ.");
        GroupPage page = GroupPage.of("search:" + userId + ":" + phone, cursor, limit, 0);
        return page.result(contacts.searchByPhone(userId, phone, page.position(), page.size() + 1), Contact::userId);
    }

    CursorPage<Contact> friends(long userId, String keyword, String cursor, int limit) {
        String term = keyword == null ? "" : keyword(keyword);
        GroupPage page = GroupPage.of("friends:" + userId + ":" + term, cursor, limit, 0);
        return page.result(contacts.friends(userId, term, page.position(), page.size() + 1), Contact::userId);
    }

    CursorPage<com.example.chatapp.group.dto.ContactDtos.Activity> activity(
            long me, String view, long peer, String cursor, int limit) {
        if (!Set.of("all", "received", "sent").contains(view) || peer < 0 || limit < 1)
            throw invalid("Bộ lọc không hợp lệ.");
        int size = Math.min(limit, 50);
        var before = com.example.chatapp.common.dto.ActivityCursor.parse(cursor);
        var rows = requests.activity(me, view, peer, before.time(), before.id(), size + 1);
        if (rows.size() <= size) return CursorPage.of(rows, null);
        var last = rows.get(size - 1);
        return CursorPage.of(rows.subList(0, size), com.example.chatapp.common.dto.ActivityCursor.encode(
                last.occurredAt(), last.requestId()));
    }

    CursorPage<Request> pending(long userId, String direction, String cursor, int limit) {
        if (!"sent".equals(direction) && !"received".equals(direction)) {
            throw invalid("direction phải là sent hoặc received.");
        }
        GroupPage page = GroupPage.of(direction + ":" + userId, cursor, limit, Long.MAX_VALUE);
        return page.result(requests.pending(userId, "received".equals(direction), page.position(), page.size() + 1),
                Request::requestId);
    }

    @Transactional
    public Request request(long sender, long receiver) {
        if (sender == receiver) throw conflict("Không thể tự gửi lời mời kết bạn.");
        List<Person> pair = lockPair(sender, receiver);
        if (contacts.areFriends(sender, receiver)) throw conflict("Hai người đã là bạn bè.");
        Request created;
        try {
            created = requests.insert(sender, receiver);
        } catch (DuplicateKeyException duplicate) {
            throw conflict("Đã có lời mời kết bạn đang chờ giữa hai người.");
        }
        events.send(Set.of(receiver), "friend.request.created",
                new RequestCreated(created.requestId(), person(pair, sender), created.createdAt()));
        return created;
    }

    @Transactional
    public Request respond(long userId, long requestId, Status next) {
        if (next == null || next == Status.PENDING) throw invalid("Trạng thái không hợp lệ.");
        Request original = requests.findOwn(userId, requestId).orElseThrow(ContactService::missing);
        long sender = original.senderId();
        long receiver = original.receiverId();
        if (userId != (next == Status.CANCELLED ? sender : receiver)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Bạn không có quyền xử lý lời mời này.");
        }
        List<Person> pair = lockPair(sender, receiver);
        if (!requests.transition(requestId, next)) throw conflict("Lời mời đã được xử lý.");
        if (next == Status.ACCEPTED) {
            try {
                contacts.addFriendship(sender, receiver);
            } catch (DuplicateKeyException duplicate) {
                throw conflict("Hai người đã là bạn bè.");
            }
        }
        events.send(Set.of(sender), "friend.request.updated", next == Status.REJECTED
                ? java.util.Map.of("requestId", Long.toString(requestId))
                : new RequestUpdated(requestId, next, person(pair, receiver)));
        events.send(Set.of(receiver), "friend.request.updated", new RequestUpdated(requestId, next, person(pair, sender)));
        return new Request(requestId, sender, receiver, next, original.createdAt());
    }

    @Transactional
    public void unfriend(long userId, long otherId) {
        if (userId == otherId) throw missing();
        lockPair(userId, otherId);
        if (!contacts.removeFriendship(userId, otherId)) throw missing();
        events.send(Set.of(userId), "friend.removed", new FriendRemoved(otherId));
        events.send(Set.of(otherId), "friend.removed", new FriendRemoved(userId));
    }

    private List<Person> lockPair(long first, long second) {
        List<Person> pair = contacts.lockActivePair(first, second);
        if (pair.size() != 2) throw missing();
        return pair;
    }

    private static Person person(List<Person> pair, long userId) {
        return pair.getFirst().userId() == userId ? pair.getFirst() : pair.getLast();
    }

    private static String keyword(String keyword) {
        String term = keyword == null ? "" : keyword.strip();
        int length = term.codePointCount(0, term.length());
        if (length < 2 || length > 100) throw invalid("Từ khóa phải có từ 2 đến 100 ký tự.");
        return term;
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }

    private static ApiException conflict(String message) {
        return new ApiException(HttpStatus.CONFLICT, "CONFLICT", message);
    }

    private static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy dữ liệu danh bạ.");
    }
}
