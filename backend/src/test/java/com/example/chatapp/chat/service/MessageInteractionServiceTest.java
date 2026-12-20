package com.example.chatapp.chat.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

import com.example.chatapp.chat.dto.MessageInteractionDto.ReactionRequest;
import com.example.chatapp.chat.repository.MessageInteractionRepository;
import com.example.chatapp.chat.repository.MessageSendRepository;
import com.example.chatapp.chat.repository.MessageViewRepository;
import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.realtime.RealtimePublisher;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class MessageInteractionServiceTest {
    private final MessageInteractionRepository repository = mock(MessageInteractionRepository.class);
    private final MessageSendRepository send = mock(MessageSendRepository.class);
    private final MessageViewRepository views = mock(MessageViewRepository.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final RealtimePublisher realtime = mock(RealtimePublisher.class);
    private final MessageInteractionService service = new MessageInteractionService(
            repository, send, views, null, null, events, realtime, null);

    @BeforeEach void begin() {
        when(views.requireVisible(3, 101)).thenReturn(42L);
        when(send.lockConversation(3, 42)).thenReturn(Optional.of("GROUP"));
        when(send.recipients(42)).thenReturn(List.of(2L, 3L, 4L));
        TransactionSynchronizationManager.initSynchronization();
    }

    @AfterEach void clear() { TransactionSynchronizationManager.clearSynchronization(); }

    @Test void onlyAfterCommitAndWithTheSameEventIdAsTheSocket() {
        when(repository.putReaction(42, 101, 3, "👍")).thenReturn(true);
        service.react(3, 101, new ReactionRequest("👍"));
        verifyNoInteractions(events, realtime);
        TransactionSynchronizationManager.getSynchronizations().forEach(sync -> sync.afterCommit());
        var ws = ArgumentCaptor.forClass(RealtimeEvent.class);
        verify(realtime).publishToUsers(eq(List.of(2L, 3L, 4L)), ws.capture());
        var notice = ArgumentCaptor.forClass(MessagePush.ReactionNotice.class);
        verify(events).publishEvent(notice.capture());
        assertEquals(new MessagePush.ReactionNotice(ws.getValue().eventId(), 42, 101, 3), notice.getValue());
    }

    @Test void blockedPeerCannotUseOldDirectMessagesToNotify() {
        when(send.lockConversation(3, 42)).thenReturn(Optional.of("DIRECT"));
        when(send.recipients(42)).thenReturn(List.of(2L, 3L));
        doThrow(new com.example.chatapp.common.exception.ApiException(
                org.springframework.http.HttpStatus.FORBIDDEN, "FORBIDDEN", "Restricted"))
                .when(send).requireContact(3, 2);
        org.junit.jupiter.api.Assertions.assertThrows(com.example.chatapp.common.exception.ApiException.class,
                () -> service.react(3, 101, new ReactionRequest("👍")));
        verifyNoInteractions(repository, events, realtime);
    }

    @Test void identicalAndRemovedReactionsDoNotPush() {
        service.react(3, 101, new ReactionRequest("👍"));
        when(repository.removeReaction(101, 3)).thenReturn(true);
        service.removeReaction(3, 101);
        TransactionSynchronizationManager.getSynchronizations().forEach(sync -> sync.afterCommit());
        verifyNoInteractions(events);
        verify(realtime).publishToUsers(any(), any());
    }
}
