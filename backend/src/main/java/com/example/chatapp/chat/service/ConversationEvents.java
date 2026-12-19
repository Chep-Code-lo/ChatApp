package com.example.chatapp.chat.service;

import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import com.example.chatapp.chat.dto.ConversationDto.Summary;
import com.example.chatapp.chat.repository.ConversationRepository;
import com.example.chatapp.chat.repository.MessageViewRepository;
import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.group.dto.GroupEventDtos.ConversationJoined;
import com.example.chatapp.realtime.RealtimePublisher;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
class ConversationEvents {
    record Delivery(List<Long> recipients, RealtimeEvent<?> event) {}

    private static final Logger log = LoggerFactory.getLogger(ConversationEvents.class);
    private final ConversationRepository conversations;
    private final MessageViewRepository messages;
    private final RealtimePublisher realtime;

    ConversationEvents(ConversationRepository conversations, MessageViewRepository messages, RealtimePublisher realtime) {
        this.conversations = conversations;
        this.messages = messages;
        this.realtime = realtime;
    }

    @TransactionalEventListener
    public void onCommit(Delivery delivery) {
        realtime.publishToUsers(delivery.recipients(), delivery.event());
    }

    // Both source events are already emitted after commit. Only read here, without borrowing
    // a second connection for each sending transaction while its resources are still bound.
    @EventListener
    public void sent(MessageSendService.Delivery delivery) {
        Message message = delivery.event().data();
        update(Long.parseLong(message.conversationId()), delivery.recipients(), message);
    }

    @EventListener
    public void joined(ConversationJoined event) {
        update(event.conversationId(), event.userIds(), null);
    }

    private void update(long conversation, Collection<Long> recipients, Message delivered) {
        try {
            var views = conversations.views(conversation, recipients);
            if (views.isEmpty()) return;
            Long latestId = views.getFirst().lastId();
            Message latest = delivered;
            if (delivered != null && !Long.valueOf(delivered.messageId()).equals(latestId)) {
                // A newer send committed first and owns the latest conversation summary.
                return;
            }
            if (latest == null && latestId != null) latest = messages.load(List.of(latestId)).get(latestId);
            var groups = new HashMap<Summary, List<Long>>();
            for (var view : views) {
                groups.computeIfAbsent(view.summary(latest), key -> new ArrayList<>()).add(view.recipient());
            }
            groups.forEach((summary, users) -> realtime.publishToUsers(users,
                    RealtimeEvent.of("conversation.updated", summary)));
        } catch (RuntimeException failure) {
            // Do not prevent the independent message.created listener or fail a committed HTTP operation.
            log.warn("Cannot deliver conversation.updated for {} ({})", conversation, failure.getClass().getSimpleName());
        }
    }
}
