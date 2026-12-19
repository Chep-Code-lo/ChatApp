package com.example.chatapp.chat.service;

import static org.mockito.Mockito.*;

import com.example.chatapp.chat.dto.ChatMessageDto.Message;
import com.example.chatapp.chat.dto.ChatMessageDto.Sender;
import com.example.chatapp.chat.dto.ChatMessageDto.Type;
import com.example.chatapp.chat.repository.MessageSendRepository;
import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.common.push.FcmClient;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class MessagePushTest {
    @Test
    void onlyIdsAreEnqueuedAndSenderIsExcluded() throws Exception {
        var repository = mock(MessageSendRepository.class);
        var fcm = mock(FcmClient.class);
        var push = new MessagePush(repository, fcm);
        try {
            when(fcm.enabled()).thenReturn(true);
            when(repository.activeDevices(42, List.of(3L))).thenReturn(List.of("device"));
            var message = new Message("101", "42", new Sender("2", "Name"), "client", Type.TEXT,
                    "private", null, null, List.of(), Map.of(), Instant.now());
            push.onMessage(new MessageSendService.Delivery(List.of(2L, 3L), RealtimeEvent.of("message.created", message)));
            verify(fcm, timeout(3000)).send("device",
                    Map.of("type", "message.created", "conversationId", "42", "messageId", "101"),
                    Map.of("priority", "NORMAL", "ttl", "3600s"));
        } finally {
            push.close();
        }
    }
}
