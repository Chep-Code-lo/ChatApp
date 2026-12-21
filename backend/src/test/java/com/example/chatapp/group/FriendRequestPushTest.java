package com.example.chatapp.group;

import static org.mockito.Mockito.*;

import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.common.push.FcmClient;
import com.example.chatapp.group.dto.ContactDtos.Person;
import com.example.chatapp.group.dto.ContactDtos.Status;
import com.example.chatapp.group.dto.GroupEventDtos.Delivery;
import com.example.chatapp.group.dto.GroupEventDtos.RequestCreated;
import com.example.chatapp.group.dto.GroupEventDtos.RequestUpdated;
import com.example.chatapp.group.repository.FriendRequestRepository;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class FriendRequestPushTest {
    private final FriendRequestRepository requests = mock(FriendRequestRepository.class);
    private final FcmClient fcm = mock(FcmClient.class);
    private final FriendRequestPush push = new FriendRequestPush(requests, fcm);
    private final Person sender = new Person(3, "Lan", null);
    private final Delivery incoming = new Delivery(Set.of(42L), RealtimeEvent.of("friend.request.created",
            new RequestCreated(81, sender, Instant.now())));

    @AfterEach void stop() { push.close(); }

    @Test void sendsOnlyIdsAndContinuesAfterDeviceFailure() throws Exception {
        when(fcm.enabled()).thenReturn(true);
        when(requests.notificationDevices(81, 3, 42, Status.PENDING)).thenReturn(List.of("old", "current"));
        doThrow(new IOException()).when(fcm).send(eq("old"), anyMap(), anyMap());
        push.onDelivery(incoming);
        verify(fcm, timeout(3000)).send("current",
                Map.of("type", "friend.request.created", "requestId", "81", "senderId", "3"),
                Map.of("priority", "HIGH", "ttl", "3600s"));
    }

    @Test void withdrawalOnlyClearsReceiverDevices() throws Exception {
        when(fcm.enabled()).thenReturn(true);
        when(requests.notificationDevices(81, 3, 42, Status.CANCELLED)).thenReturn(List.of("receiver"));
        push.onDelivery(new Delivery(Set.of(3L), RealtimeEvent.of("friend.request.updated",
                new RequestUpdated(81, Status.CANCELLED, new Person(42, "An", null)))));
        push.onDelivery(new Delivery(Set.of(42L), RealtimeEvent.of("friend.request.updated",
                new RequestUpdated(81, Status.CANCELLED, sender))));
        verify(requests, timeout(3000)).notificationDevices(81, 42, 3, Status.CANCELLED);
        verify(fcm, timeout(3000)).send("receiver",
                Map.of("type", "friend.request.updated", "requestId", "81", "senderId", "3"),
                Map.of("priority", "NORMAL", "ttl", "3600s"));
    }

    @Test void disabledOrUnrelatedDeliveryNeverReadsDevices() {
        push.onDelivery(incoming);
        when(fcm.enabled()).thenReturn(true);
        push.onDelivery(new Delivery(Set.of(42L), RealtimeEvent.of("group.updated", Map.of())));
        verifyNoInteractions(requests);
    }
}
