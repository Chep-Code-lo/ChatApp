package com.example.chatapp.chat.service;

import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import com.example.chatapp.chat.dto.ChatMessageDto.Result;
import com.example.chatapp.chat.dto.ChatMessageDto.Send;
import com.example.chatapp.chat.dto.ChatMessageDto.Type;
import com.example.chatapp.chat.repository.MessageSendRepository;
import com.example.chatapp.chat.repository.MessageSendRepository.Stored;
import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.ratelimit.MessageRateLimit;
import com.example.chatapp.media.service.MediaAttachmentService;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
public class MessageSendService {
    public record Delivery(List<Long> recipients, RealtimeEvent<Message> event) {}

    private static final Logger log = LoggerFactory.getLogger(MessageSendService.class);
    private final MessageSendRepository repository;
    private final MediaAttachmentService media;
    private final ApplicationEventPublisher events;
    private final MessageRateLimit limit;

    public MessageSendService(MessageSendRepository repository, MediaAttachmentService media,
                              ApplicationEventPublisher events, MessageRateLimit limit) {
        this.repository = repository;
        this.media = media;
        this.events = events;
        this.limit = limit;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public Result send(long user, long conversation, Send request) {
        String type = repository.lockConversation(user, conversation).orElseThrow(MessageSendService::missing);
        if ("CLOSED".equals(type)) {
            throw new ApiException(HttpStatus.CONFLICT, "GROUP_CLOSED", "Nhóm đã đóng.");
        }
        List<Long> recipients = repository.recipients(conversation);
        if (!recipients.contains(user) || ("DIRECT".equals(type) && recipients.size() != 2)) throw missing();

        String clientId = request.clientMessageId().toString();
        if ("DIRECT".equals(type)) {
            repository.requireContact(user, recipients.get(0) == user ? recipients.get(1) : recipients.get(0));
        }
        var existing = repository.find(user, clientId);
        if (existing.isPresent()) return replay(existing.get(), conversation, request);
        if (request.replyToMessageId() != null && !repository.canReply(conversation, request.replyToMessageId())) {
            throw missing();
        }

        limit.acquire(user, 1);
        long id;
        try {
            id = repository.insert(user, conversation, request);
        } catch (DuplicateKeyException race) {
            return replay(repository.find(user, clientId).orElseThrow(() -> race), conversation, request);
        }
        List<AttachmentDto> files = List.of();
        if (request.type() != Type.TEXT) {
            var ids = request.attachmentIds().stream().map(Long::valueOf).toList();
            var kind = AttachmentDto.Kind.valueOf(request.type().name());
            var lockedFiles = media.lockForMessage(user, kind, ids);
            files = List.copyOf(lockedFiles.attachments());
            if (!fileIds(files).equals(request.attachmentIds()) || files.stream().anyMatch(file -> file.kind() != kind)) {
                throw new IllegalStateException("Media attachment mismatch");
            }
            repository.link(conversation, id, request.type(), ids);
            media.markAttached(lockedFiles);
        }
        repository.advance(conversation, id, user);
        Message message = repository.response(id, files, Map.of());
        if ("DIRECT".equals(type)) {
            long peer = recipients.get(0) == user ? recipients.get(1) : recipients.get(0);
            // Existing DIRECT sockets consume this through @TransactionalEventListener.
            events.publishEvent(new DirectChatService.Changed(user, peer, conversation));
        }
        deliverAfterCommit(recipients, message);
        return new Result(message, true);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void notifyDirectSend(long sender, long peer, long messageId) {
        var message = repository.response(messageId, repository.attachments(messageId), Map.of());
        deliverAfterCommit(List.of(sender, peer), message);
    }

    private void deliverAfterCommit(List<Long> recipients, Message message) {
        var delivery = new Delivery(List.copyOf(recipients), RealtimeEvent.of("message.created", message));
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                try {
                    events.publishEvent(delivery);
                } catch (RuntimeException failure) {
                    log.warn("Cannot deliver message.created for message {}", message.messageId());
                }
            }
        });
    }

    private static boolean sameSend(long storedChat, String storedType, String storedText, Long storedReply,
                            boolean forwarded, long chat, String type, String text, Long reply) {
        return storedChat == chat && !forwarded && type.equals(storedType)
                && Objects.equals(storedText, text) && Objects.equals(storedReply, reply);
    }

    private Result replay(Stored stored, long conversation, Send request) {
        if (!sameSend(stored.conversationId(), stored.type().name(), stored.text(), stored.replyId(),
                stored.forwarded(), conversation, request.type().name(), request.text(), request.replyToMessageId()))
            throw conflict();
        List<AttachmentDto> files = stored.type() == Type.TEXT ? List.of() : repository.attachments(stored.id());
        if (!fileIds(files).equals(request.attachmentIds())) throw conflict();
        return new Result(repository.response(stored.id(), files, repository.reactions(stored.id())), false);
    }

    private static List<String> fileIds(List<AttachmentDto> files) {
        return files.stream().map(AttachmentDto::fileId).toList();
    }

    private static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy hội thoại hoặc tin nhắn");
    }

    private static ApiException conflict() {
        return new ApiException(HttpStatus.CONFLICT, "CONFLICT", "Mã tin nhắn đã được sử dụng");
    }
}
