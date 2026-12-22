package com.example.chatapp.group;

import com.example.chatapp.group.dto.ContactDtos.Status;
import com.example.chatapp.group.dto.GroupEventDtos;
import com.example.chatapp.group.dto.GroupEventDtos.RequestCreated;
import com.example.chatapp.group.dto.GroupEventDtos.RequestUpdated;
import com.example.chatapp.group.repository.FriendRequestRepository;
import com.example.chatapp.common.push.PushHandler;
import com.example.chatapp.common.push.PushQueue;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
public class FriendRequestPush implements PushHandler {
    private final FriendRequestRepository requests;
    private final PushQueue queue;

    @EventListener
    public void onDelivery(GroupEventDtos.Delivery delivery) {
        if (delivery.recipients().size() != 1 || !queue.enabled()) return;
        long receiver = delivery.recipients().iterator().next();
        var event = delivery.event();
        if ("friend.request.created".equals(event.type()) && event.data() instanceof RequestCreated created) {
            enqueue(created.requestId(), created.sender().userId(), receiver, Status.PENDING);
        } else if ("friend.request.updated".equals(event.type()) && event.data() instanceof RequestUpdated updated) {
            enqueue(updated.requestId(), updated.otherUser().userId(), receiver, updated.status());
        }
    }

    private void enqueue(long request, long sender, long receiver, Status status) {
        var data = Map.of("type", status == Status.PENDING ? "friend.request.created" : "friend.request.updated",
                "requestId", Long.toString(request), "senderId", Long.toString(sender));
        queue.offer(new Notice(channel(), data, List.of(receiver), status.name()));
    }

    @Override public Channel channel() { return Channel.FRIEND; }

    @Override public Delivery resolve(Notice notice) {
        Status status = Status.valueOf(notice.status());
        var devices = requests.notificationDevices(notice.id("requestId"), notice.id("senderId"),
                notice.recipients().getFirst(), status);
        return new Delivery(devices, notice.data(), status == Status.PENDING ? "HIGH" : "NORMAL");
    }
}
