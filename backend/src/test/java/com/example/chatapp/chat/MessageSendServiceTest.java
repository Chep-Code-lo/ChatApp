package com.example.chatapp.chat;

import com.example.chatapp.common.ratelimit.MessageRateLimit;

import com.example.chatapp.chat.dto.ChatMessageDto.Send;
import com.example.chatapp.chat.dto.ChatMessageDto.Type;
import com.example.chatapp.chat.repository.MessageSendRepository;
import com.example.chatapp.chat.repository.MessageSendRepository.Stored;
import com.example.chatapp.chat.service.MessageSendService;
import com.example.chatapp.common.dto.AttachmentDto;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.media.service.MediaAttachmentService;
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
    private final MediaAttachmentService media = mock(MediaAttachmentService.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final MessageSendService service = new MessageSendService(repo, media, events, new MessageRateLimit());
    private final UUID client = UUID.randomUUID();
    private final Send request = new Send(client, Type.VOICE, null, null, List.of("41"));
    private final Stored stored = new Stored(7, 3, Type.VOICE, null, null, false);
    private final AttachmentDto file = new AttachmentDto("41", AttachmentDto.Kind.VOICE, "a.m4a",
            "audio/mp4", 2000, 500L, null, null, false);

    private final MediaAttachmentService.LockedFiles locked = mock(MediaAttachmentService.LockedFiles.class);

    @BeforeEach
    void setup() {
        TransactionSynchronizationManager.initSynchronization();
        when(repo.lockConversation(1, 3)).thenReturn(Optional.of("GROUP"));
        when(repo.recipients(3)).thenReturn(List.of(1L, 2L));
        when(repo.insert(1, 3, request)).thenReturn(7L);
        when(repo.attachments(7)).thenReturn(List.of(file));
        when(locked.attachments()).thenReturn(List.of(file));
        when(media.lockForMessage(1, AttachmentDto.Kind.VOICE, List.of(41L))).thenReturn(locked);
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
        verifyNoInteractions(media, events);
    }

    @Test
    void blockedDirectCannotInsertAttachOrNotify() {
        when(repo.lockConversation(1, 3)).thenReturn(Optional.of("DIRECT"));
        when(repo.recipients(3)).thenReturn(List.of(2L, 1L));
        doThrow(new ApiException(org.springframework.http.HttpStatus.FORBIDDEN, "FORBIDDEN", "Restricted"))
                .when(repo).requireContact(1, 2);

        assertEquals("FORBIDDEN", assertThrows(ApiException.class, () -> service.send(1, 3, request)).getCode());
        verify(repo, never()).insert(anyLong(), anyLong(), any());
        verifyNoInteractions(media, events);
    }

    @Test
    void newMessageBindsOnceAndDeliversOnlyAfterCommit() {
        assertTrue(service.send(1, 3, request).created());
        verify(repo, never()).requireContact(anyLong(), anyLong());
        var order = inOrder(repo, media);
        order.verify(repo).insert(1, 3, request);
        order.verify(media).lockForMessage(1, AttachmentDto.Kind.VOICE, List.of(41L));
        order.verify(repo).link(3, 7, Type.VOICE, List.of(41L));
        order.verify(media).markAttached(same(locked));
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
        verifyNoInteractions(media, events);
    }

    @Test
    void duplicateInsertRechecksTheWinningMessage() {
        when(repo.find(1, client.toString())).thenReturn(Optional.empty(), Optional.of(stored));
        when(repo.insert(1, 3, request)).thenThrow(new DuplicateKeyException("duplicate"));
        assertFalse(service.send(1, 3, request).created());
        verifyNoInteractions(media, events);
    }

    @Test
    void sameClientIdWithAnotherFileIsConflict() {
        when(repo.find(1, client.toString())).thenReturn(Optional.of(stored));
        Send other = new Send(client, Type.VOICE, null, null, List.of("42"));
        assertEquals("CONFLICT", assertThrows(ApiException.class, () -> service.send(1, 3, other)).getCode());
        verifyNoInteractions(media, events);
    }

    @Test
    void textDoesNotLockOrAttachFiles() {
        var text = new Send(client, Type.TEXT, "hello", null, List.of());
        when(repo.insert(1, 3, text)).thenReturn(8L);
        assertTrue(service.send(1, 3, text).created());
        verifyNoInteractions(media);
        verify(repo, never()).link(anyLong(), anyLong(), any(), anyList());
        verify(repo).advance(3, 8, 1);
    }

    @Test
    void incompleteBindingCannotCreateLinksOrNotify() {
        when(locked.attachments()).thenReturn(List.of());
        assertThrows(IllegalStateException.class, () -> service.send(1, 3, request));
        verify(repo, never()).link(anyLong(), anyLong(), any(), anyList());
        verify(media, never()).markAttached(any());
        verifyNoInteractions(events);
    }

    @Test
    void failedTransitionCannotAdvanceOrNotify() {
        doThrow(new ApiException(org.springframework.http.HttpStatus.CONFLICT, "CONFLICT", "File unavailable"))
                .when(media).markAttached(locked);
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
