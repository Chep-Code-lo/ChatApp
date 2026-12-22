package com.example.chatapp.call.service;

import static org.mockito.Mockito.*;

import com.example.chatapp.call.repository.CallRepository;
import com.example.chatapp.call.repository.RoomRepository;
import com.example.chatapp.common.push.PushFixture;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class IncomingPushTest extends PushFixture {
    private final CallRepository calls = mock(CallRepository.class);
    private final RoomRepository rooms = mock(RoomRepository.class);
    private static final Map<String,String> DELIVERY = Map.of("priority", "HIGH", "ttl", "30s");

    private IncomingPush push;

    @BeforeEach void setup() {
        push = new IncomingPush(calls, rooms, queue);
        start(push);
    }

    @Test void voiceKeepsExistingPayloadAndCancelsAllCalleeDevices() throws Exception {
        var call = mock(CallRepository.Call.class);
        when(calls.caller(0)).thenReturn(new CallRepository.Caller("1", "Lan", null));
        when(call.status()).thenReturn("RINGING");
        when(calls.find(17, 42, false)).thenReturn(Optional.of(call));
        when(calls.tokens(42)).thenReturn(List.of("device"));
        push.notify(new CallService.Incoming(42, "17", "Lan"));
        dispatcher.drain();
        verify(fcm, timeout(3000)).send("device", Map.of("callId", "17", "callerName", "Lan"), DELIVERY);
        push.stop(new CallService.StopRinging(42, 17));
        dispatcher.drain();
        verify(fcm, timeout(3000)).send("device", Map.of("type", "call.dismissed", "callId", "17"), DELIVERY);
    }

    @Test void inviteFailureOnOneDeviceDoesNotSuppressOthersAndJoinStopsOnlyJoiningUser() throws Exception {
        when(rooms.alertTokens(17, 0, false)).thenReturn(List.of("offline", "other"));
        when(rooms.alertTokens(17, 42, true)).thenReturn(List.of("another-device"));
        doThrow(new IOException()).when(fcm).send(eq("offline"), anyMap(), anyMap());
        push.room(new RoomService.RoomAlert(17, 0, false));
        var invite = Map.of("type", "room.incoming", "roomId", "17");
        dispatcher.drain();
        verify(fcm, timeout(3000)).send("offline", invite, DELIVERY);
        dispatcher.drain();
        verify(fcm, timeout(3000)).send("other", invite, DELIVERY);
        push.room(new RoomService.RoomAlert(17, 42, true));
        dispatcher.drain();
        verify(fcm, timeout(3000)).send("another-device", Map.of("type", "room.dismissed", "roomId", "17"), DELIVERY);
        verifyNoInteractions(calls);
    }

    @Test void retryRechecksRingingAndNeverSendsAfterTheCallEnds() throws Exception {
        var call = mock(CallRepository.Call.class);
        when(call.status()).thenReturn("RINGING", "ENDED");
        when(calls.find(17, 42, false)).thenReturn(Optional.of(call));
        when(calls.caller(0)).thenReturn(new CallRepository.Caller("1", "Lan", null));
        when(calls.tokens(42)).thenReturn(List.of("device"));
        doThrow(new IOException()).when(fcm).send(eq("device"), anyMap(), anyMap());
        push.notify(new CallService.Incoming(42, "17", "Lan"));
        dispatcher.drain();
        verify(fcm, timeout(3000)).send(eq("device"), anyMap(), anyMap());
        org.awaitility.Awaitility.await().atMost(java.time.Duration.ofSeconds(5)).untilAsserted(() -> {
            dispatcher.drain();
            verify(calls, times(2)).find(17, 42, false);
        });
        verify(calls, times(1)).tokens(42);
        verify(fcm, times(1)).send(eq("device"), anyMap(), anyMap());
    }

    @Test void disabledFirebaseDoesNotQueryDevices() {
        when(fcm.enabled()).thenReturn(false);
        push.room(new RoomService.RoomAlert(17, 0, false));
        push.notify(new CallService.Incoming(42, "17", "Lan"));
        push.stop(new CallService.StopRinging(42, 17));
        verifyNoInteractions(calls, rooms);
    }
}
