package com.example.chatapp.chat.service;

import com.example.chatapp.chat.dto.ConversationDto.Opened;
import com.example.chatapp.chat.dto.ConversationDto.Summary;
import com.example.chatapp.chat.repository.ConversationListRepository;
import com.example.chatapp.chat.repository.DirectChatRepository;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.common.exception.ApiException;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class ConversationService {
    public record Delivery(long recipient, RealtimeEvent<Summary> event) {}
    private static final Logger log = LoggerFactory.getLogger(ConversationService.class);
    private final DirectChatRepository direct;
    private final ConversationListRepository conversations;
    private final ApplicationEventPublisher events;

    public ConversationService(DirectChatRepository direct, ConversationListRepository conversations,
                               ApplicationEventPublisher events) {
        this.direct = direct;
        this.conversations = conversations;
        this.events = events;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Opened open(long user, Long peer) {
        if (peer == null || peer <= 0 || peer == user) throw invalid("Người đối thoại không hợp lệ");
        var pair = direct.openPair(user, peer).orElseThrow(ConversationService::missing);
        Summary mine = conversations.get(user, pair.id());
        if (mine == null) throw missing();
        if (pair.created()) {
            Summary theirs = conversations.get(peer, pair.id());
            if (theirs == null) throw missing();
            events.publishEvent(new DirectChatService.Changed(user, peer, pair.id()));
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    deliver(user, mine);
                    deliver(peer, theirs);
                }
            });
        }
        return new Opened(mine, pair.created());
    }

    private void deliver(long recipient, Summary summary) {
        try {
            events.publishEvent(new Delivery(recipient, RealtimeEvent.of("conversation.updated", summary)));
        } catch (RuntimeException failure) {
            log.warn("Cannot publish conversation.updated for conversation {}", summary.conversationId(), failure);
        }
    }

    public CursorPage<Summary> list(long user, String keyword, String cursor, int limit) {
        if (limit <= 0) throw invalid("limit phải lớn hơn 0");
        int size = Math.min(limit, 50);
        String filter = keyword == null ? "" : keyword.strip();
        Position position = cursor == null ? new Position(null, 0) : Position.parse(cursor, user, filter);
        var rows = conversations.list(user, filter, position.time(), position.id(), size + 1);
        if (rows.size() <= size) return CursorPage.of(rows, null);
        Summary last = rows.get(size - 1);
        return CursorPage.of(rows.subList(0, size), Position.encode(last, user, filter));
    }

    private record Position(LocalDateTime time, long id) {
        static String encode(Summary last, long user, String filter) {
            String value = last.updatedAt().atOffset(ZoneOffset.UTC).toLocalDateTime() + "|"
                    + last.conversationId() + "|" + user + "|" + filter;
            return Base64.getUrlEncoder().withoutPadding().encodeToString(value.getBytes(StandardCharsets.UTF_8));
        }

        static Position parse(String cursor, long user, String filter) {
            try {
                String value = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
                String[] parts = value.split("[|]", 4);
                if (parts.length == 4 && parts[2].equals(Long.toString(user)) && parts[3].equals(filter)) {
                    long id = Long.parseLong(parts[1]);
                    LocalDateTime time = LocalDateTime.parse(parts[0]);
                    if (id > 0 && time.getYear() >= 1000 && time.getYear() <= 9999) return new Position(time, id);
                }
            } catch (IllegalArgumentException | DateTimeException ignored) {
                // Malformed encoding, timestamp and ID have the same API error.
            }
            throw invalid("Cursor không hợp lệ");
        }
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }

    private static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy người dùng hoặc hội thoại");
    }
}
