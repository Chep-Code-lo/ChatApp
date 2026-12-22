package com.example.chatapp.call.service;

import com.example.chatapp.call.repository.CallRepository;
import com.example.chatapp.call.repository.RoomRepository;
import com.example.chatapp.common.push.PushHandler;
import com.example.chatapp.common.push.PushQueue;
import java.util.List;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
@RequiredArgsConstructor
public class IncomingPush implements PushHandler {
    private final CallRepository calls;
    private final RoomRepository rooms;
    private final PushQueue queue;

    @TransactionalEventListener
    public void notify(CallService.Incoming call) {
        queue.offer(new Notice(channel(), Map.of("callId", call.id()), List.of(call.callee()), "RINGING"));
    }

    @TransactionalEventListener
    public void stop(CallService.StopRinging call) {
        queue.offer(new Notice(channel(), Map.of("type", "call.dismissed", "callId", Long.toString(call.id())),
                List.of(call.callee()), "DISMISS"));
    }

    @TransactionalEventListener
    public void room(RoomService.RoomAlert alert) {
        queue.offer(new Notice(channel(), Map.of("type", alert.dismiss() ? "room.dismissed" : "room.incoming",
                "roomId", Long.toString(alert.roomId())), List.of(alert.target()), alert.dismiss() ? "DISMISS" : "INVITE"));
    }

    @Override public Channel channel() { return Channel.CALL; }

    @Override public Delivery resolve(Notice notice) {
        long target = notice.recipients().getFirst();
        var data = notice.data();
        if (data.containsKey("roomId")) {
            return new Delivery(rooms.alertTokens(notice.id("roomId"), target, "DISMISS".equals(notice.status())),
                    data, "HIGH");
        }
        if ("RINGING".equals(notice.status())) {
            var call = calls.find(notice.id("callId"), target, false).orElse(null);
            if (call == null || !"RINGING".equals(call.status()) || call.timeout() != null) {
                return new Delivery(List.of(), data, "HIGH");
            }
            data = Map.of("callId", data.get("callId"), "callerName", calls.caller(call.callerId()).displayName());
        }
        return new Delivery(calls.tokens(target), data, "HIGH");
    }
}
