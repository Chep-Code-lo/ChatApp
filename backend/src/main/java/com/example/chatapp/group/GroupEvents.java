package com.example.chatapp.group;

import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.group.dto.GroupEventDtos.ConversationJoined;
import com.example.chatapp.group.dto.GroupEventDtos.Delivery;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Component
class GroupEvents {
    private static final Logger log = LoggerFactory.getLogger(GroupEvents.class);
    private final ApplicationEventPublisher publisher;

    GroupEvents(ApplicationEventPublisher publisher) {
        this.publisher = publisher;
    }

    void send(Set<Long> recipients, String type, Object data) {
        if (!recipients.isEmpty()) {
            afterCommit(new Delivery(recipients, RealtimeEvent.of(type, data)));
        }
    }

    void joined(long conversationId, Set<Long> userIds) {
        if (!userIds.isEmpty()) afterCommit(new ConversationJoined(conversationId, userIds));
    }

    private void afterCommit(Object event) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) {
            throw new IllegalStateException("Group events require an active transaction");
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                try {
                    publisher.publishEvent(event);
                } catch (RuntimeException failure) {
                    // A failed delivery cannot undo a committed write. Clients resync via REST.
                    log.warn("Group event delivery failed ({}, {})", event.getClass().getSimpleName(),
                            failure.getClass().getSimpleName());
                }
            }
        });
    }
}
