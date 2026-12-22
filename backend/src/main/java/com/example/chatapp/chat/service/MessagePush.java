package com.example.chatapp.chat.service;

import com.example.chatapp.chat.repository.MessageSendRepository;
import com.example.chatapp.common.push.PushHandler;
import com.example.chatapp.common.push.PushQueue;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class MessagePush implements PushHandler {
    private final MessageSendRepository repository;
    private final PushQueue queue;

    public record ReactionNotice(String eventId, long conversation, long message, long actor) {}

    @EventListener
    public void onReaction(ReactionNotice reaction) {
        if (!queue.enabled()) return;
        var data = Map.of("type", "message.reaction.updated", "eventId", reaction.eventId(),
                "conversationId", Long.toString(reaction.conversation()), "messageId", Long.toString(reaction.message()),
                "userId", Long.toString(reaction.actor()));
        queue.offer(new Notice(channel(), data, List.of(), ""));
    }

    // Delivery is published after commit. Keep only identifiers in the bounded queue.
    @EventListener
    public void onMessage(MessageSendService.Delivery delivery) {
        if (!queue.enabled()) return;
        var message = delivery.event().data();
        String id = message.messageId();
        String conversation = message.conversationId();
        long sender = Long.parseLong(message.sender().userId());
        var recipients = delivery.recipients().stream().filter(user -> user != sender).toList();
        if (recipients.isEmpty()) return;
        queue.offer(new Notice(channel(), Map.of("type", "message.created", "conversationId", conversation, "messageId", id),
                recipients, ""));
    }

    @Override public Channel channel() { return Channel.CHAT; }

    @Override public Delivery resolve(Notice notice) {
        boolean message = "message.created".equals(notice.data().get("type"));
        long id = notice.id("conversationId");
        var devices = message ? repository.activeDevices(id, notice.recipients())
                : repository.reactionDevices(id, notice.id("messageId"), notice.id("userId"));
        return new Delivery(devices, notice.data(), message ? "HIGH" : "NORMAL");
    }
}
