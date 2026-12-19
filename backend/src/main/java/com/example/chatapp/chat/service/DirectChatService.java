package com.example.chatapp.chat.service;

import com.example.chatapp.chat.dto.DirectChatDto.Conversation;
import com.example.chatapp.chat.dto.DirectChatDto.Message;
import com.example.chatapp.chat.dto.DirectChatDto.Person;
import com.example.chatapp.chat.dto.DirectChatDto.Send;
import com.example.chatapp.chat.repository.DirectChatRepository;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.ratelimit.MessageRateLimit;
import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Function;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class DirectChatService {
    public record Changed(long userId, long peerId, long conversationId) {}

    private final DirectChatRepository repository;
    private final ApplicationEventPublisher events;
    private final MessageSendService delivery;
    private final MessageRateLimit limit;
    private final ConversationService conversations;

    public DirectChatService(DirectChatRepository repository, ApplicationEventPublisher events,
                             MessageSendService delivery, MessageRateLimit limit, ConversationService conversations) {
        this.conversations = conversations;
        this.repository = repository;
        this.events = events;
        this.delivery = delivery;
        this.limit = limit;
    }

    public CursorPage<Person> users(long me, String query, String after, int limit) {
        checkLimit(limit);
        if (query == null || query.isBlank()) {
            return CursorPage.of(List.of(), null);
        }
        return page(repository.users(me, cursor(after, 0), limit + 1, pattern(query)), limit,
                person -> Long.toString(person.userId()));
    }

    public CursorPage<Conversation> conversations(long me, String query, String before, int limit) {
        checkLimit(limit);
        LocalDateTime time = null;
        long id = 0;
        if (before != null) {
            try {
                int delimiter = before.indexOf(',');
                time = LocalDateTime.parse(before.substring(0, delimiter));
                id = cursor(before.substring(delimiter + 1), 0);
            } catch (IndexOutOfBoundsException | java.time.DateTimeException exception) {
                throw invalid("Cursor không hợp lệ");
            }
        }
        return page(repository.conversations(me, time, id, limit + 1, pattern(query)), limit,
                item -> item.updatedAt() + "," + item.conversationId());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Conversation open(long me, long peer) {
        if (peer <= 0 || me == peer) {
            throw invalid("Người đối thoại không hợp lệ");
        }
<<<<<<< HEAD
        var pair = repository.openPair(me, peer).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "CHAT_USER_NOT_FOUND", "Không tìm thấy người đối thoại"));
        if (pair.created()) {
            events.publishEvent(new Changed(me, peer, pair.id()));
        }
        return conversation(me, pair.id());
=======
        var opened = conversations.open(me, peer);
        return conversation(me, Long.parseLong(opened.conversation().conversationId()));
>>>>>>> main
    }

    public Conversation conversation(long me, long id) {
        return repository.conversation(me, id).orElseThrow(DirectChatService::missingConversation);
    }

    public CursorPage<Message> messages(long me, long id, String before, String after, String query, int limit) {
        checkLimit(limit);
        conversation(me, id);
        if (after != null && (before != null || query != null)) {
            throw invalid("Không thể kết hợp after với before hoặc q");
        }
        if (query != null && query.isBlank()) {
            return CursorPage.of(List.of(), null);
        }
        boolean newer = after != null;
        return page(repository.messages(id, newer ? cursor(after, 0) : cursor(before, Long.MAX_VALUE),
                limit + 1, query == null ? null : pattern(query), newer), limit,
                message -> Long.toString(message.messageId()));
    }

    public Message message(long me, long id, long messageId) {
        conversation(me, id);
        return repository.message(id, messageId).orElseThrow(DirectChatService::missingMessage);
    }

    public CursorPage<Message> searchMessages(long me, String query, String before, int limit) {
        checkLimit(limit);
        if (query.isBlank()) {
            return CursorPage.of(List.of(), null);
        }
        return page(repository.searchMessages(me, cursor(before, Long.MAX_VALUE), limit + 1, pattern(query)),
                limit, message -> Long.toString(message.messageId()));
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Message send(long me, long id, Send input) {
        long peer = repository.lockPeer(me, id).orElseThrow(DirectChatService::missingConversation);
        String clientId = input.clientMessageId().toString();
        String content = input.originalText();
        var existing = repository.sentMessage(me, clientId);
        if (existing.isPresent()) {
            return matchingReplay(existing.get(), id, content);
        }
        limit.acquire(me, 1);
        try {
            repository.insertMessage(id, me, clientId, content);
        } catch (DuplicateKeyException duplicate) {
            // The same sender may retry the UUID against a different conversation concurrently.
            var stored = repository.sentMessage(me, clientId).orElseThrow(() -> duplicate);
            return matchingReplay(stored, id, content);
        }
        var stored = repository.sentMessage(me, clientId).orElseThrow();
        repository.onSent(id, peer, stored.messageId());
        delivery.notifyDirectSend(me, peer, stored.messageId());
        events.publishEvent(new Changed(me, peer, id));
        return stored;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Conversation read(long me, long id, long messageId) {
        conversation(me, id); // Only DIRECT conversations belong to this compatibility route.
        conversations.read(me, id, messageId);
        return conversation(me, id);
    }

    private static Message matchingReplay(Message stored, long id, String content) {
        if (stored.conversationId() != id || !"TEXT".equals(stored.type()) || !content.equals(stored.originalText())) {
            throw new ApiException(HttpStatus.CONFLICT, "CHAT_CLIENT_ID_CONFLICT",
                    "Mã tin nhắn đã được sử dụng cho yêu cầu khác");
        }
        return stored;
    }

    private static String pattern(String query) {
        String keyword = query == null ? "" : query.strip();
        if (keyword.length() > 100) {
            throw invalid("Từ khóa không được quá 100 ký tự");
        }
        return "%" + keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private static long cursor(String value, long fallback) {
        if (value == null) {
            return fallback;
        }
        try {
            long id = Long.parseLong(value);
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ignored) {
            // Report malformed and out-of-range IDs with the same API error.
        }
        throw invalid("Cursor không hợp lệ");
    }

    private static void checkLimit(int limit) {
        if (limit < 1 || limit > 100) {
            throw invalid("limit phải nằm trong khoảng từ 1 đến 100");
        }
    }

    private static <T> CursorPage<T> page(List<T> items, int limit, Function<T, String> cursor) {
        if (items.size() <= limit) {
            return CursorPage.of(items, null);
        }
        return CursorPage.of(items.subList(0, limit), cursor.apply(items.get(limit - 1)));
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }

    private static ApiException missingConversation() {
        return new ApiException(HttpStatus.NOT_FOUND, "DIRECT_CHAT_NOT_FOUND", "Không tìm thấy cuộc trò chuyện");
    }

    private static ApiException missingMessage() {
        return new ApiException(HttpStatus.NOT_FOUND, "CHAT_MESSAGE_NOT_FOUND", "Không tìm thấy tin nhắn");
    }
}
