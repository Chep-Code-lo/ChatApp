package com.example.chatapp.chat.service;

import static org.mockito.Mockito.*;

import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import com.example.chatapp.chat.dto.ChatMessageDto.Sender;
import com.example.chatapp.chat.dto.ChatMessageDto.Type;
import com.example.chatapp.chat.repository.MessageSendRepository;
import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.common.push.PushFixture;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class MessagePushTest extends PushFixture {
    private final MessageSendRepository repository = mock(MessageSendRepository.class);
    private MessagePush push;

    @BeforeEach void setup() {
        push = new MessagePush(repository, queue);
        start(push);
    }

    @Test
    void reactionUsesOnlyAuthorDevicesAndIdentifiersFromTheCommittedEvent() throws Exception {
        when(repository.reactionDevices(42, 101, 3)).thenReturn(List.of("author-device"));
        String event = java.util.UUID.randomUUID().toString();
        push.onReaction(new MessagePush.ReactionNotice(event, 42, 101, 3));
        dispatcher.drain();
        verify(fcm, timeout(3000)).send("author-device", Map.of("type", "message.reaction.updated",
                "eventId", event, "conversationId", "42", "messageId", "101", "userId", "3"),
                Map.of("priority", "NORMAL", "ttl", "3600s"));
        verify(repository, never()).activeDevices(anyLong(), anyList());
    }

    @Test
    void onlyIdsAreEnqueuedAndSenderIsExcluded() throws Exception {
        when(repository.activeDevices(42, List.of(3L))).thenReturn(List.of("offline", "device"));
        doThrow(new java.io.IOException()).when(fcm).send(eq("offline"), anyMap(), anyMap());
        var message = new Message("101", "42", new Sender("2", "Name"), "client", Type.TEXT,
                "private", null, null, List.of(), Map.of(), Instant.now());
        push.onMessage(new MessageSendService.Delivery(List.of(2L, 3L), RealtimeEvent.of("message.created", message)));
        dispatcher.drain();
        verify(fcm, timeout(3000)).send("device",
                Map.of("type", "message.created", "conversationId", "42", "messageId", "101"),
                Map.of("priority", "HIGH", "ttl", "3600s"));
    }
}
