package com.example.chatapp.chat.service;

import com.example.chatapp.chat.repository.MessageSendRepository;
import com.example.chatapp.common.push.FcmClient;
import jakarta.annotation.PreDestroy;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class MessagePush {
    private final MessageSendRepository repository;
    private final FcmClient fcm;
    private final ThreadPoolExecutor workers = new ThreadPoolExecutor(2, 2, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(128), Thread.ofPlatform().name("message-push-", 0).factory());

    public record ReactionNotice(String eventId, long conversation, long message, long actor) {}

    @EventListener
    public void onReaction(ReactionNotice reaction) {
        if (!fcm.enabled()) return;
        var data = Map.of("type", "message.reaction.updated", "eventId", reaction.eventId(),
                "conversationId", Long.toString(reaction.conversation()), "messageId", Long.toString(reaction.message()),
                "userId", Long.toString(reaction.actor()));
        enqueue(data, () -> repository.reactionDevices(reaction.conversation(), reaction.message(), reaction.actor()));
    }

    // Delivery is published after commit. Keep only identifiers in the bounded queue.
    @EventListener
    public void onMessage(MessageSendService.Delivery delivery) {
        if (!fcm.enabled()) return;
        var message = delivery.event().data();
        String id = message.messageId();
        String conversation = message.conversationId();
        long sender = Long.parseLong(message.sender().userId());
        var recipients = delivery.recipients().stream().filter(user -> user != sender).toList();
        if (recipients.isEmpty()) return;
        enqueue(Map.of("type", "message.created", "conversationId", conversation, "messageId", id),
                () -> repository.activeDevices(Long.parseLong(conversation), recipients));
    }

    private void enqueue(Map<String, String> data, Supplier<List<String>> devices) {
        try {
            workers.execute(() -> send(data, devices));
        } catch (RejectedExecutionException busy) {
            log.warn("Message notification queue full");
        }
    }

    private void send(Map<String, String> data, Supplier<List<String>> devices) {
        try {
            var android = Map.of("priority", "message.created".equals(data.get("type")) ? "HIGH" : "NORMAL",
                    "ttl", "3600s");
            for (var device : devices.get()) {
                try {
                    fcm.send(device, data, android);
                } catch (InterruptedException stop) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (Exception failure) {
                    log.warn("FCM message delivery unavailable ({})", failure.getClass().getSimpleName());
                }
            }
        } catch (RuntimeException unavailable) {
            log.warn("Message devices unavailable ({})", unavailable.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void close() {
        workers.shutdownNow();
    }
}
