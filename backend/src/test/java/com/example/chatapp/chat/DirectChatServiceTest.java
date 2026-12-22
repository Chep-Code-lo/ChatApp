package com.example.chatapp.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.chatapp.chat.dto.DirectChatDto.Message;
import com.example.chatapp.chat.dto.DirectChatDto.Person;
import com.example.chatapp.chat.dto.DirectChatDto.Send;
import com.example.chatapp.chat.repository.DirectChatRepository;
import com.example.chatapp.chat.service.DirectChatService;
import com.example.chatapp.chat.service.MessageSendService;
import com.example.chatapp.chat.service.ConversationService;
import com.example.chatapp.common.ratelimit.MessageRateLimit;
import com.example.chatapp.common.exception.ApiException;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.context.ApplicationEventPublisher;

class DirectChatServiceTest {
    private final DirectChatRepository repository = Mockito.mock(DirectChatRepository.class);
    private final ApplicationEventPublisher events = Mockito.mock(ApplicationEventPublisher.class);
    private final DirectChatService chat = new DirectChatService(repository, events,
            Mockito.mock(MessageSendService.class), new MessageRateLimit(), Mockito.mock(ConversationService.class));

    @Test
    void doesNotWriteToAnInaccessibleConversation() {
        when(repository.lockPeer(1, 8)).thenReturn(Optional.empty());
        UUID clientId = UUID.randomUUID();
        assertThatThrownBy(() -> chat.send(1, 8, new Send(clientId, "Olá")))
                .isInstanceOfSatisfying(ApiException.class,
                        failure -> assertThat(failure.getCode()).isEqualTo("DIRECT_CHAT_NOT_FOUND"));
        verify(repository, never()).insertMessage(8, 1, clientId.toString(), "Olá");
    }

    @Test
    void retriesUseTheStoredMessageAndRejectReusedIdsWithDifferentContent() {
        UUID clientId = UUID.randomUUID();
        var stored = new Message(9, 8, new Person(1, "Sender", null),
                clientId.toString(), "TEXT", "Hello", LocalDateTime.now(), null);
        when(repository.lockPeer(1, 8)).thenReturn(Optional.of(2L));
        when(repository.sentMessage(1, clientId.toString())).thenReturn(Optional.of(stored));

        assertThat(chat.send(1, 8, new Send(clientId, "Hello"))).isEqualTo(stored);
        assertThatThrownBy(() -> chat.send(1, 8, new Send(clientId, "Different")))
                .isInstanceOfSatisfying(ApiException.class,
                        failure -> assertThat(failure.getCode()).isEqualTo("CHAT_CLIENT_ID_CONFLICT"));
        var reply = new Message(9, 8, stored.sender(), clientId.toString(), "TEXT", "Hello",
                stored.createdAt(), null, 4L, false);
        when(repository.sentMessage(1, clientId.toString())).thenReturn(Optional.of(reply));
        assertThatThrownBy(() -> chat.send(1, 8, new Send(clientId, "Hello")))
                .isInstanceOfSatisfying(ApiException.class,
                        failure -> assertThat(failure.getCode()).isEqualTo("CHAT_CLIENT_ID_CONFLICT"));
        verify(repository, never()).onSent(8, 2, 9);
    }

    @Test
    void escapesSearchWildcardsAndTakesTheCursorFromTheLastReturnedUser() {
        var first = new Person(2, "First", null);
        var second = new Person(3, "Second", null);
        when(repository.users(1, 0, 2, "%!%!_!!%")).thenReturn(List.of(first, second));

        var results = chat.users(1, "%_!", null, 1);

        assertThat(results.items()).containsExactly(first);
        assertThat(results.nextCursor()).isEqualTo("2");
        assertThat(results.hasMore()).isTrue();
    }
}
