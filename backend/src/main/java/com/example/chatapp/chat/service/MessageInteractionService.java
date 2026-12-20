package com.example.chatapp.chat.service;

import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import com.example.chatapp.chat.dto.MessageInteractionDto.ForwardRequest;
import com.example.chatapp.chat.dto.MessageInteractionDto.ForwardResult;
import com.example.chatapp.chat.dto.MessageInteractionDto.Reaction;
import com.example.chatapp.chat.dto.MessageInteractionDto.ReactionRequest;
import com.example.chatapp.chat.dto.MessageInteractionDto.ReactionUpdated;
import com.example.chatapp.chat.repository.MessageInteractionRepository;
import com.example.chatapp.chat.repository.MessageSendRepository;
import com.example.chatapp.chat.repository.MessageViewRepository;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.ratelimit.MessageRateLimit;
import com.example.chatapp.realtime.RealtimePublisher;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;

@Service
@RequiredArgsConstructor
@Slf4j
public class MessageInteractionService {
    private final MessageInteractionRepository repository;
    private final MessageSendRepository send;
    private final MessageViewRepository views;
    private final MessageRateLimit limit;
    private final ChatCursor cursors;
    private final ApplicationEventPublisher events;
    private final RealtimePublisher realtime;
    private final JsonMapper json;

    private record Target(boolean direct, List<Long> recipients) {}

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public ForwardResult forward(long user, long source, ForwardRequest request) {
        long origin = views.requireVisible(user, source);
        var destinations = request.conversationIds().stream().map(Long::valueOf).toList();
        var targets = lockTargets(user, origin, destinations);
        String hash = fingerprint(source, destinations);
        var previous = repository.reserve(user, request.clientRequestId(), hash);
        if (previous.isPresent()) {
            if (!hash.equals(previous.get().requestHash())) {
                throw new ApiException(HttpStatus.CONFLICT, "CONFLICT", "Yêu cầu chuyển tiếp đã được sử dụng");
            }
            return new ForwardResult(List.of(json.readValue(previous.get().resultJson(), Message[].class)), false);
        }

        limit.acquire(user, destinations.size());
        var ids = new ArrayList<Long>(destinations.size());
        for (long conversation : destinations) {
            long id = repository.copyMessage(source, user, conversation);
            repository.copyAttachments(source, conversation, id);
            send.advance(conversation, id, user);
            ids.add(id);
        }
        var loaded = views.load(ids);
        List<Message> messages = ids.stream().map(id -> Objects.requireNonNull(loaded.get(id))).toList();
        repository.saveResult(user, request.clientRequestId(), json.writeValueAsString(messages));
        for (Message message : messages) {
            long conversation = Long.parseLong(message.conversationId());
            Target target = targets.get(conversation);
            if (target.direct()) {
                long peer = target.recipients().get(0) == user ? target.recipients().get(1) : target.recipients().get(0);
                events.publishEvent(new DirectChatService.Changed(user, peer, conversation));
            }
            var delivery = new MessageSendService.Delivery(target.recipients(),
                    RealtimeEvent.of("message.created", message));
            afterCommit(() -> events.publishEvent(delivery));
        }
        return new ForwardResult(messages, true);
    }

    private Map<Long, Target> lockTargets(long user, long origin, List<Long> destinations) {
        // Include the source so two simultaneous A -> B and B -> A requests take locks in the same order.
        var ordered = new TreeSet<>(destinations);
        ordered.add(origin);
        var targets = new HashMap<Long, Target>();
        for (long id : ordered) {
            String type = send.lockConversation(user, id).orElseThrow(MessageInteractionService::missing);
            if (!destinations.contains(id)) {
                if ("CLOSED".equals(type)) throw missing();
                continue;
            }
            if ("CLOSED".equals(type)) {
                throw new ApiException(HttpStatus.CONFLICT, "GROUP_CLOSED", "Nhóm đã đóng");
            }
            List<Long> recipients = send.recipients(id);
            boolean direct = "DIRECT".equals(type);
            if (!recipients.contains(user) || (direct && recipients.size() != 2)) throw missing();
            if (direct) send.requireContact(user, recipients.get(0) == user ? recipients.get(1) : recipients.get(0));
            targets.put(id, new Target(direct, List.copyOf(recipients)));
        }
        return targets;
    }

    private static String fingerprint(long source, List<Long> destinations) {
        String payload = source + "/" + new TreeSet<>(destinations);
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(payload.getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void react(long user, long message, ReactionRequest request) {
        changeReaction(user, message, request.emoji());
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void removeReaction(long user, long message) {
        changeReaction(user, message, null);
    }

    private void changeReaction(long user, long message, String emoji) {
        long conversation = views.requireVisible(user, message);
        String type = send.lockConversation(user, conversation).orElseThrow(MessageInteractionService::missing);
        if ("CLOSED".equals(type)) throw missing();
        var recipients = List.copyOf(send.recipients(conversation));
        if (emoji != null && "DIRECT".equals(type)) {
            if (recipients.size() != 2 || !recipients.contains(user)) throw missing();
            send.requireContact(user, recipients.get(0) == user ? recipients.get(1) : recipients.get(0));
        }
        boolean changed = emoji == null ? repository.removeReaction(message, user)
                : repository.putReaction(conversation, message, user, emoji);
        if (!changed) return;
        var update = new ReactionUpdated(Long.toString(message), Long.toString(conversation),
                Long.toString(user), emoji, send.reactions(message));
        var event = RealtimeEvent.of("message.reaction.updated", update);
        afterCommit(() -> realtime.publishToUsers(recipients, event));
        if (emoji != null) afterCommit(() -> events.publishEvent(
                new MessagePush.ReactionNotice(event.eventId(), conversation, message, user)));
    }

    @Transactional(readOnly = true)
    public CursorPage<Reaction> reactions(long user, long message, String cursor, int limit) {
        long conversation = views.requireVisible(user, message);
        int size = Math.min(limit, 50);
        if (size < 1) throw invalidPage();
        var scope = new ChatCursor.Scope(user, conversation, ChatCursor.Direction.REACTIONS, Long.toString(message));
        var position = cursors.decode(scope, cursor);
        long after = position == null ? 0 : position.id();
        var rows = repository.reactions(message, after, size + 1);
        if (rows.size() <= size) return CursorPage.of(rows, null);
        long last = Long.parseLong(rows.get(size - 1).userId());
        return CursorPage.of(rows.subList(0, size), cursors.encode(scope, last, 0));
    }

    private static void afterCommit(Runnable publication) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try {
                    publication.run();
                } catch (RuntimeException failure) {
                    log.warn("Cannot publish committed chat interaction", failure);
                }
            }
        });
    }

    private static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy hội thoại hoặc tin nhắn");
    }

    private static ApiException invalidPage() {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Tham số phân trang không hợp lệ");
    }
}
