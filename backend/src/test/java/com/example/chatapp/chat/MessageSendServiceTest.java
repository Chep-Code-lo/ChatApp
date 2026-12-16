package com.example.chatapp.chat;

import com.example.chatapp.chat.dto.ChatMessageDto.Send;
import com.example.chatapp.chat.dto.ChatMessageDto.Type;
import com.example.chatapp.chat.repository.MessageSendRepository;
import com.example.chatapp.chat.repository.MessageSendRepository.Stored;
import com.example.chatapp.chat.service.MessageFileBinder;
import com.example.chatapp.chat.service.MessageSendService;
import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.common.exception.ApiException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class MessageSendServiceTest {
    private final MessageSendRepository repo = mock(MessageSendRepository.class);
    private final MessageFileBinder binder = mock(MessageFileBinder.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final MessageSendService service = new MessageSendService(repo, Optional.of(binder), events);
    private final UUID client = UUID.randomUUID();
    private final Send request = new Send(client, Type.VOICE, null, null, List.of("41"));
    private final Stored stored = new Stored(7, 3, Type.VOICE, null, null, false);
    private final AttachmentDto file = new AttachmentDto("41", AttachmentDto.Kind.VOICE, "a.m4a",
            "audio/mp4", 2000, 500L, null, null, false);

    private final MessageFileBinder.LockedFiles locked = () -> List.of(file);

    @BeforeEach
    void setup() {
        TransactionSynchronizationManager.initSynchronization();
        when(repo.lockConversation(1, 3)).thenReturn(Optional.of("GROUP"));
        when(repo.recipients(3)).thenReturn(List.of(1L, 2L));
        when(repo.insert(1, 3, request)).thenReturn(7L);
        when(repo.attachments(7)).thenReturn(List.of(file));
        when(binder.lockForMessage(1, AttachmentDto.Kind.VOICE, List.of(41L))).thenReturn(locked);
    }

    @AfterEach
    void cleanup() {
        TransactionSynchronizationManager.clearSynchronization();
    }

    @Test
    void validatesVoiceAndText() {
        assertThrows(ApiException.class, () -> new Send(client, Type.VOICE, "", null, List.of("41")));
        assertThrows(ApiException.class, () -> new Send(client, Type.VOICE, null, null, List.of()));
        assertThrows(ApiException.class, () -> new Send(client, Type.VOICE, null, null, List.of("41", "42")));
        assertThrows(ApiException.class, () -> new Send(client, Type.TEXT, "hi", null, List.of("41")));
        assertThrows(ApiException.class, () -> new Send(client, Type.IMAGE, null, null, List.of("41", "41")));
        assertThrows(ApiException.class, () -> new Send(client, Type.FILE, null, null, List.of("0")));
    }

    @Test
    void unauthorizedUserCannotProbeDedupOrFiles() {
        assertEquals("NOT_FOUND", assertThrows(ApiException.class, () -> service.send(9, 3, request)).getCode());
        verify(repo, never()).find(anyLong(), anyString());
        verifyNoInteractions(binder, events);
    }

    @Test
    void newMessageBindsOnceAndDeliversOnlyAfterCommit() {
        assertTrue(service.send(1, 3, request).created());
        var order = inOrder(repo, binder);
        order.verify(repo).insert(1, 3, request);
        order.verify(binder).lockForMessage(1, AttachmentDto.Kind.VOICE, List.of(41L));
        order.verify(repo).link(3, 7, Type.VOICE, List.of(41L));
        order.verify(binder).markAttached(same(locked));
        order.verify(repo).advance(3, 7, 1);
        verifyNoInteractions(events);
        TransactionSynchronizationManager.getSynchronizations().forEach(sync -> sync.afterCommit());
        verify(events).publishEvent(any(MessageSendService.Delivery.class));
    }

    @Test
    void sameFileReplayDoesNotRequirePendingFile() {
        when(repo.find(1, client.toString())).thenReturn(Optional.of(stored));
        assertFalse(service.send(1, 3, request).created());
        verify(repo, never()).advance(anyLong(), anyLong(), anyLong());
        verifyNoInteractions(binder, events);
    }

    @Test
    void duplicateInsertRechecksTheWinningMessage() {
        when(repo.find(1, client.toString())).thenReturn(Optional.empty(), Optional.of(stored));
        when(repo.insert(1, 3, request)).thenThrow(new DuplicateKeyException("duplicate"));
        assertFalse(service.send(1, 3, request).created());
        verifyNoInteractions(binder, events);
    }

    @Test
    void sameClientIdWithAnotherFileIsConflict() {
        when(repo.find(1, client.toString())).thenReturn(Optional.of(stored));
        Send other = new Send(client, Type.VOICE, null, null, List.of("42"));
        assertEquals("CONFLICT", assertThrows(ApiException.class, () -> service.send(1, 3, other)).getCode());
        verifyNoInteractions(binder, events);
    }

    @Test
    void missingMediaCannotAdvanceConversation() {
        var unavailable = new MessageSendService(repo, Optional.empty(), events);
        assertEquals(503, assertThrows(ApiException.class, () -> unavailable.send(1, 3, request)).getStatus().value());
        verify(repo, never()).advance(anyLong(), anyLong(), anyLong());
        verifyNoInteractions(events);
    }

    @Test
    void incompleteBindingCannotCreateLinksOrNotify() {
        when(binder.lockForMessage(1, AttachmentDto.Kind.VOICE, List.of(41L))).thenReturn(List::of);
        assertThrows(IllegalStateException.class, () -> service.send(1, 3, request));
        verify(repo, never()).link(anyLong(), anyLong(), any(), anyList());
        verify(binder, never()).markAttached(any());
        verifyNoInteractions(events);
    }

    @Test
    void failedTransitionCannotAdvanceOrNotify() {
        doThrow(new ApiException(org.springframework.http.HttpStatus.CONFLICT, "CONFLICT", "File unavailable"))
                .when(binder).markAttached(locked);
        assertEquals("CONFLICT", assertThrows(ApiException.class, () -> service.send(1, 3, request)).getCode());
        verify(repo).link(3, 7, Type.VOICE, List.of(41L));
        verify(repo, never()).advance(anyLong(), anyLong(), anyLong());
        assertTrue(TransactionSynchronizationManager.getSynchronizations().isEmpty());
        verifyNoInteractions(events);
    }

    @Test
    void inaccessibleReplyCannotBeInserted() {
        var reply = new Send(client, Type.TEXT, "hi", 123L, List.of());
        assertEquals("NOT_FOUND", assertThrows(ApiException.class, () -> service.send(1, 3, reply)).getCode());
        verify(repo, never()).insert(anyLong(), anyLong(), any());
    }
}
