package com.example.chatapp.call.service;

import com.example.chatapp.call.repository.CallRepository;
import com.example.chatapp.call.repository.RoomRepository;
import com.example.chatapp.common.push.FcmClient;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@Slf4j
@RequiredArgsConstructor
public class IncomingPush {
    private final CallRepository calls;
    private final RoomRepository rooms;
    private final FcmClient fcm;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), Thread.ofPlatform().name("call-push-", 0).factory());
    // Backpressure stays on the dispatch workers, never on a transaction or request thread.
    private final ThreadPoolExecutor senders = new ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), Thread.ofPlatform().name("call-fcm-", 0).factory(),
            new ThreadPoolExecutor.CallerRunsPolicy());

    @TransactionalEventListener
    public void notify(CallService.Incoming call) {
        enqueue(() -> send(call));
    }

    @TransactionalEventListener
    public void stop(CallService.StopRinging call) {
        enqueue(() -> dispatch(calls.tokens(call.callee()),
                Map.of("type", "call.dismissed", "callId", Long.toString(call.id()))));
    }

    @TransactionalEventListener
    public void room(RoomService.RoomAlert alert) {
        enqueue(() -> dispatch(rooms.alertTokens(alert.roomId(), alert.target(), alert.dismiss()),
                Map.of("type", alert.dismiss() ? "room.dismissed" : "room.incoming",
                        "roomId", Long.toString(alert.roomId()))));
    }

    private void enqueue(Runnable task) {
        if (!fcm.enabled()) return;
        try {
            workers.execute(() -> {
                try {
                    task.run();
                } catch (RuntimeException failure) {
                    log.warn("Call push unavailable ({})", failure.getClass().getSimpleName());
                }
            });
        } catch (RejectedExecutionException ex) {
            log.warn("Incoming call notification queue full");
        }
    }

    private void send(CallService.Incoming call) {
        var current = calls.find(Long.parseLong(call.id()), call.callee(), false);
        if (current.isEmpty() || !"RINGING".equals(current.get().status()) || current.get().timeout() != null) return;
        dispatch(calls.tokens(call.callee()), Map.of("callId", call.id(), "callerName", call.name()));
    }

    private void dispatch(List<String> devices, Map<String, String> payload) {
        for (String device : devices) senders.execute(() -> deliver(device, payload));
    }

    private void deliver(String device, Map<String, String> payload) {
        try {
            fcm.send(device, payload, Map.of("priority", "HIGH", "ttl", "30s"));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("FCM call delivery unavailable ({})", e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void close() {
        workers.shutdownNow();
        senders.shutdownNow();
    }
}
