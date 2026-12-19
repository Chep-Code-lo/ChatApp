package com.example.chatapp.chat.service;

<<<<<<< HEAD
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
=======
import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import com.example.chatapp.chat.dto.ConversationDto.Detail;
import com.example.chatapp.chat.dto.ConversationDto.History;
import com.example.chatapp.chat.dto.ConversationDto.Opened;
import com.example.chatapp.chat.dto.ConversationDto.ReadReceipt;
import com.example.chatapp.chat.dto.ConversationDto.Summary;
import com.example.chatapp.chat.repository.ConversationRepository;
import com.example.chatapp.chat.repository.ConversationRepository.View;
import com.example.chatapp.chat.repository.DirectChatRepository;
import com.example.chatapp.chat.repository.MessageSendRepository;
import com.example.chatapp.chat.repository.MessageViewRepository;
import com.example.chatapp.chat.service.ChatCursor.Direction;
import com.example.chatapp.chat.service.ChatCursor.Scope;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.common.exception.ApiException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
>>>>>>> main
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
<<<<<<< HEAD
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
=======

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
public class ConversationService {
    private final ConversationRepository conversations;
    private final MessageViewRepository messages;
    private final MessageSendRepository sending;
    private final DirectChatRepository direct;
    private final ChatCursor cursors;
    private final ApplicationEventPublisher events;

    public ConversationService(ConversationRepository conversations, MessageViewRepository messages,
                               MessageSendRepository sending, DirectChatRepository direct,
                               ChatCursor cursors, ApplicationEventPublisher events) {
        this.conversations = conversations;
        this.messages = messages;
        this.sending = sending;
        this.direct = direct;
        this.cursors = cursors;
>>>>>>> main
        this.events = events;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
<<<<<<< HEAD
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
=======
    public Opened open(long user, long peer) {
        if (peer <= 0 || user == peer) throw invalid("Người đối thoại không hợp lệ");
        long low = Math.min(user, peer);
        long high = Math.max(user, peer);
        // The legacy DIRECT endpoint acquires these same locks in ascending order.
        if (!direct.lockActiveUser(low) || !direct.lockActiveUser(high)) throw ConversationRepository.missing();
        var pair = direct.pair(low, high);
        if (pair.isPresent()) return new Opened(detail(user, pair.get()), false);

        long id = direct.create(user, low, high);
        var views = conversations.views(id, List.of(low, high));
        for (var view : views) {
            events.publishEvent(new ConversationEvents.Delivery(List.of(view.recipient()),
                    RealtimeEvent.of("conversation.updated", view.summary(null))));
        }
        events.publishEvent(new DirectChatService.Changed(user, peer, id));
        var own = views.stream().filter(view -> view.recipient() == user).findFirst().orElseThrow();
        return new Opened(new Detail(own.summary(null), conversations.members(id)), true);
    }

    public CursorPage<Summary> list(long user, String keyword, String cursor, int limit) {
        int size = limit(limit);
        String filter = keyword == null ? "" : keyword(keyword);
        var scope = new Scope(user, 0, Direction.LIST, filter);
        var position = cursors.decode(scope, cursor);
        LocalDateTime time = position == null ? null :
                LocalDateTime.ofInstant(Instant.ofEpochMilli(position.updatedMillis()), ZoneOffset.UTC);
        var rows = conversations.list(user, filter, time, position == null ? 0 : position.id(), size + 1);
        var page = rows.subList(0, Math.min(rows.size(), size));
        String next = null;
        if (rows.size() > size) {
            View last = page.getLast();
            next = cursors.encode(scope, last.id(), last.updatedAt().toEpochMilli());
        }
        return CursorPage.of(summaries(page), next);
    }

    public Detail detail(long user, long conversation) {
        var rows = conversations.views(conversation, List.of(user));
        if (rows.isEmpty()) throw ConversationRepository.missing();
        return new Detail(summaries(rows).getFirst(), conversations.members(conversation));
    }

    private List<Summary> summaries(List<View> rows) {
        var latest = messages.load(rows.stream().map(View::lastId).filter(Objects::nonNull).toList());
        return rows.stream().map(row -> row.summary(row.lastId() == null ? null : latest.get(row.lastId()))).toList();
    }

    public History history(long user, long conversation, String before, String after, int limit) {
        if (before != null && after != null) throw invalid("Không gửi đồng thời before và after");
        var afterScope = new Scope(user, conversation, Direction.AFTER, "");
        var page = after == null
                ? messagePage(new Scope(user, conversation, Direction.BEFORE, ""), before, limit)
                : messagePage(afterScope, after, limit);
        String sync = null;
        if (!page.items().isEmpty()) {
            var newest = after == null ? page.items().getFirst() : page.items().getLast();
            sync = cursors.encode(afterScope, Long.parseLong(newest.messageId()), 0);
        }
        return new History(page.items(), page.nextCursor(), page.hasMore(), sync);
    }

    public CursorPage<Message> search(long user, long conversation, String keyword, String cursor, int limit) {
        return messagePage(new Scope(user, conversation, Direction.SEARCH, keyword(keyword)), cursor, limit);
    }

    private CursorPage<Message> messagePage(Scope scope, String cursor, int limit) {
        int size = limit(limit);
        var position = cursors.decode(scope, cursor);
        conversations.requireMember(scope.user(), scope.conversation());
        var rows = conversations.history(scope.conversation(), position == null ? null : position.id(),
                scope.direction() == Direction.AFTER, scope.keyword(), size + 1);
        var ids = rows.subList(0, Math.min(rows.size(), size));
        var batch = messages.load(ids);
        String next = rows.size() > size ? cursors.encode(scope, ids.getLast(), 0) : null;
        return CursorPage.of(ids.stream().map(batch::get).toList(), next);
    }

    public Message message(long user, long id) {
        messages.requireVisible(user, id);
        return messages.load(List.of(id)).get(id);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void read(long user, long conversation, long message) {
        if (message <= 0) throw invalid("Mã tin nhắn không hợp lệ");
        // Serialize the marker and counter update with sends, forwards and membership changes.
        String type = sending.lockConversation(user, conversation).filter(value -> !"CLOSED".equals(value))
                .orElseThrow(ConversationRepository::missing);
        if (!sending.canReply(conversation, message)) throw ConversationRepository.missing();
        if (!conversations.advanceRead(user, conversation, message)) return;
        var receipt = new ReadReceipt(Long.toString(conversation), Long.toString(user),
                Long.toString(message), Instant.now());
        var recipients = conversations.recipients(conversation);
        if ("DIRECT".equals(type)) {
            recipients.stream().filter(id -> id != user).findFirst().ifPresent(peer ->
                    events.publishEvent(new DirectChatService.Changed(user, peer, conversation)));
        }
        events.publishEvent(new ConversationEvents.Delivery(recipients,
                RealtimeEvent.of("conversation.read", receipt)));
    }

    private static int limit(int value) {
        if (value < 1) throw invalid("Giới hạn trang phải dương");
        return Math.min(value, 50);
    }

    private static String keyword(String value) {
        String term = value == null ? "" : value.strip();
        int length = term.codePointCount(0, term.length());
        if (length < 2 || length > 100) throw invalid("Từ khóa phải có từ 2 đến 100 ký tự");
        return term;
>>>>>>> main
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }
<<<<<<< HEAD

    private static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy người dùng hoặc hội thoại");
    }
=======
>>>>>>> main
}
