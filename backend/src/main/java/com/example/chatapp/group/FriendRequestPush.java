package com.example.chatapp.group;

import com.example.chatapp.common.push.FcmClient;
import com.example.chatapp.group.dto.ContactDtos.Status;
import com.example.chatapp.group.dto.GroupEventDtos.Delivery;
import com.example.chatapp.group.dto.GroupEventDtos.RequestCreated;
import com.example.chatapp.group.dto.GroupEventDtos.RequestUpdated;
import com.example.chatapp.group.repository.FriendRequestRepository;
import jakarta.annotation.PreDestroy;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/** GroupEvents publishes Delivery after commit. Never put names or invitation text into FCM. */
@Component
@RequiredArgsConstructor
@Slf4j
public class FriendRequestPush {
    private final FriendRequestRepository requests;
    private final FcmClient fcm;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128), Thread.ofPlatform().name("friend-push-", 0).factory());

    @EventListener
    public void onDelivery(Delivery delivery) {
        if (delivery.recipients().size() != 1 || !fcm.enabled()) return;
        long receiver = delivery.recipients().iterator().next();
        var event = delivery.event();
        if ("friend.request.created".equals(event.type()) && event.data() instanceof RequestCreated created) {
            enqueue(created.requestId(), created.sender().userId(), receiver, Status.PENDING);
        } else if ("friend.request.updated".equals(event.type()) && event.data() instanceof RequestUpdated updated) {
            enqueue(updated.requestId(), updated.otherUser().userId(), receiver, updated.status());
        }
    }

    private void enqueue(long request, long sender, long receiver, Status status) {
        try {
            workers.execute(() -> {
                try {
                    boolean incoming = status == Status.PENDING;
                    var data = Map.of("type", incoming ? "friend.request.created" : "friend.request.updated",
                            "requestId", Long.toString(request), "senderId", Long.toString(sender));
                    var android = Map.of("priority", incoming ? "HIGH" : "NORMAL", "ttl", "3600s");
                    for (String token : requests.notificationDevices(request, sender, receiver, status)) {
                        try {
                            fcm.send(token, data, android);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            return;
                        } catch (Exception failure) {
                            log.warn("Friend request push failed ({})", failure.getClass().getSimpleName());
                        }
                    }
                } catch (RuntimeException unavailable) {
                    log.warn("Friend request devices unavailable ({})", unavailable.getClass().getSimpleName());
                }
            });
        } catch (RejectedExecutionException busy) {
            log.warn("Friend request notification queue full");
        }
    }

    @PreDestroy
    void close() {
        workers.shutdownNow();
    }
}
