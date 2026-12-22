package com.example.chatapp.chat.service;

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
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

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
        this.events = events;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Opened open(long user, Long peer) {
        if (peer == null || peer <= 0 || peer == user) throw invalid("Người đối thoại không hợp lệ");
        var pair = direct.openPair(user, peer).orElseThrow(ConversationRepository::missing);
        if (!pair.created()) return new Opened(detail(user, pair.id()), false);

        long id = pair.id();
        var views = conversations.views(id, List.of(user, peer));
        for (var view : views) {
            events.publishEvent(new ConversationEvents.Delivery(List.of(view.recipient()),
                    RealtimeEvent.of("conversation.updated", view.summary(null))));
        }
        events.publishEvent(new DirectChatService.Changed(user, peer, id));
        var own = views.stream().filter(view -> view.recipient() == user).findFirst().orElseThrow();
        return new Opened(new Detail(own.summary(null), conversations.members(id)), true);
    }

    public enum Kind { GROUP, DIRECT }

    public CursorPage<Summary> list(long user, String keyword, String cursor, int limit) {
        return list(user, keyword, cursor, limit, null);
    }

    public CursorPage<Summary> list(long user, String keyword, String cursor, int limit, Kind type) {
        int size = limit(limit);
        String filter = keyword == null ? "" : keyword(keyword, type == Kind.GROUP ? 1 : 2);
        Direction directory = type == null ? Direction.LIST
                : type == Kind.GROUP ? Direction.GROUP_LIST : Direction.DIRECT_LIST;
        var scope = new Scope(user, 0, directory, filter);
        var position = cursors.decode(scope, cursor);
        LocalDateTime time = position == null ? null :
                LocalDateTime.ofInstant(Instant.ofEpochMilli(position.updatedMillis()), ZoneOffset.UTC);
        var rows = conversations.list(user, filter, time, position == null ? 0 : position.id(),
                size + 1, type == null ? null : type.name());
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
        var view = rows.getFirst();
        var members = conversations.members(conversation);
        String token = null;
        if (view.unread() > 0 && view.lastId() != null) {
            long read = members.stream().filter(m -> m.userId().equals(Long.toString(user)))
                    .map(m -> m.lastReadMessageId()).filter(Objects::nonNull)
                    .mapToLong(Long::parseLong).findFirst().orElse(0);
            token = cursors.unread(user, conversation, read, view.lastId(), view.unread());
        }
        return new Detail(summaries(rows).getFirst(), members, token);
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
        return keyword(value, 2);
    }

    private static String keyword(String value, int minimum) {
        String term = value == null ? "" : value.strip();
        int length = term.codePointCount(0, term.length());
        if (length < minimum || length > 100) throw invalid("Từ khóa phải có từ " + minimum + " đến 100 ký tự");
        return term;
    }

    private static ApiException invalid(String message) {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message);
    }
}
