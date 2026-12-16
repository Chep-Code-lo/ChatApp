package com.example.chatapp.call.service;

import com.example.chatapp.call.repository.CallRepository;
import com.example.chatapp.common.push.FcmClient;
import jakarta.annotation.PreDestroy;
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
    private final FcmClient fcm;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(64), Thread.ofPlatform().name("call-push-", 0).factory());

    @TransactionalEventListener
    public void notify(CallService.Incoming call) {
        if (!fcm.enabled()) return;
        try {
            workers.execute(() -> send(call));
        } catch (RejectedExecutionException ex) {
            log.warn("Incoming call notification queue full");
        }
    }

    private void send(CallService.Incoming call) {
        try {
            var devices = calls.tokens(call.callee());
            if (devices.isEmpty()) return;
            for (String device : devices) {
                var current = calls.find(Long.parseLong(call.id()), call.callee(), false);
                if (current.isEmpty() || !"RINGING".equals(current.get().status()) || current.get().timeout() != null) return;
                fcm.send(device, Map.of("callId", call.id(), "callerName", call.name()),
                        Map.of("priority", "HIGH", "ttl", "30s"));
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.warn("FCM call delivery unavailable ({})", e.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void close() {
        workers.shutdownNow();
    }
}
