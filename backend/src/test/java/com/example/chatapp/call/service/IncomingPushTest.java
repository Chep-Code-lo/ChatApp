package com.example.chatapp.call.service;

import static org.mockito.Mockito.*;

import com.example.chatapp.call.repository.CallRepository;
import com.example.chatapp.call.repository.RoomRepository;
import com.example.chatapp.common.push.FcmClient;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class IncomingPushTest {
    private final CallRepository calls = mock(CallRepository.class);
    private final RoomRepository rooms = mock(RoomRepository.class);
    private final FcmClient fcm = mock(FcmClient.class);
    private final IncomingPush push = new IncomingPush(calls, rooms, fcm);
    private static final Map<String,String> DELIVERY = Map.of("priority", "HIGH", "ttl", "30s");

    @AfterEach void stop() { push.close(); }

    @Test void voiceKeepsExistingPayloadAndCancelsAllCalleeDevices() throws Exception {
        when(fcm.enabled()).thenReturn(true);
        var call = mock(CallRepository.Call.class);
        when(call.status()).thenReturn("RINGING");
        when(calls.find(17, 42, false)).thenReturn(Optional.of(call));
        when(calls.tokens(42)).thenReturn(List.of("device"));
        push.notify(new CallService.Incoming(42, "17", "Lan"));
        verify(fcm, timeout(3000)).send("device", Map.of("callId", "17", "callerName", "Lan"), DELIVERY);
        push.stop(new CallService.StopRinging(42, 17));
        verify(fcm, timeout(3000)).send("device", Map.of("type", "call.dismissed", "callId", "17"), DELIVERY);
    }

    @Test void inviteFailureOnOneDeviceDoesNotSuppressOthersAndJoinStopsOnlyJoiningUser() throws Exception {
        when(fcm.enabled()).thenReturn(true);
        when(rooms.alertTokens(17, 0, false)).thenReturn(List.of("offline", "other"));
        when(rooms.alertTokens(17, 42, true)).thenReturn(List.of("another-device"));
        doThrow(new IOException()).when(fcm).send(eq("offline"), anyMap(), anyMap());
        push.room(new RoomService.RoomAlert(17, 0, false));
        var invite = Map.of("type", "room.incoming", "roomId", "17");
        verify(fcm, timeout(3000)).send("offline", invite, DELIVERY);
        verify(fcm, timeout(3000)).send("other", invite, DELIVERY);
        push.room(new RoomService.RoomAlert(17, 42, true));
        verify(fcm, timeout(3000)).send("another-device", Map.of("type", "room.dismissed", "roomId", "17"), DELIVERY);
        verifyNoInteractions(calls);
    }

    @Test void disabledFirebaseDoesNotQueryDevices() {
        push.room(new RoomService.RoomAlert(17, 0, false));
        push.notify(new CallService.Incoming(42, "17", "Lan"));
        push.stop(new CallService.StopRinging(42, 17));
        verifyNoInteractions(calls, rooms);
    }
}
