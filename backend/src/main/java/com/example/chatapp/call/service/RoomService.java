package com.example.chatapp.call.service;

import com.example.chatapp.call.repository.CallRepository;
import com.example.chatapp.call.repository.RoomRepository;
import com.example.chatapp.call.repository.RoomRepository.*;
import com.example.chatapp.chat.repository.ConversationRepository;
import com.example.chatapp.common.dto.ActivityCursor;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.dto.RealtimeEvent;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Transactional(isolation = Isolation.READ_COMMITTED)
public class RoomService {
    private static final int MAX_PEERS = 6;
    private final RoomRepository rooms;
    private final ConversationRepository chats;
    private final CallRepository calls;
    private final ApplicationEventPublisher events;

    public record Participant(String userId, String displayName, Long avatarFileId) {}
    public record Snapshot(String roomId, String conversationId, String callerId, String title, String media,
                           String status, String membership, boolean selected, Instant createdAt,
                           Instant connectedAt, List<Participant> participants) {}
    public record Signal(long target, String kind, String payload) {}
    // A zero target addresses all invitees. A join/decline silences only that account's devices.
    public record RoomAlert(long roomId, long target, boolean dismiss) {}

    public Snapshot start(CurrentUser me, long chat, String media, UUID key) {
        if (key == null || media == null || !Set.of("VIDEO","AUDIO").contains(media)) throw CallService.invalid();
        String type = rooms.lockConversation(chat, me.userId()).orElseThrow(RoomService::missing);
        var retry = rooms.replay(me.userId(), key);
        if (retry.isPresent()) {
            Room previous = require(retry.get(), false);
            if (previous.conversationId()!=chat || !previous.media().equals(media)) throw conflict("CONFLICT");
            return snapshot(me,previous,rooms.members(previous.id()));
        }
        var current = rooms.live(chat);
        if (current.isPresent()) {
            Room room = require(current.get(), true);
            if (!room.media().equals(media)) throw conflict("ROOM_ACTIVE");
            return change(me,room.id(),"join");
        }
        if ("DIRECT".equals(type)) {
            if (!"VIDEO".equals(media)) throw CallService.invalid();
            long peer = chats.recipients(chat).stream().filter(id -> !id.equals(me.userId()))
                    .findFirst().orElseThrow(RoomService::missing);
            if (!calls.lockUsers(me.userId(),peer) || !calls.friends(me.userId(),peer)) throw missing();
            var busy = calls.busy(me.userId(),peer);
            if (busy.contains(me.userId())) throw conflict("CALLER_BUSY");
            if (busy.contains(peer)) throw conflict("CALLEE_BUSY");
        } else if (rooms.busy(me.userId())) throw conflict("CALLER_BUSY");
        long id = rooms.create(chat,me,media,key);
        Room room = require(id,false);
        var members = rooms.members(id);
        if (members.size()<2) throw conflict("NO_PARTICIPANTS");
        notifyRoom(room,members,"room.incoming");
        events.publishEvent(new RoomAlert(id, 0, false));
        return snapshot(me,room,members);
    }

    public Snapshot detail(CurrentUser me, long id) {
        return snapshot(me,require(id,false),rooms.members(id));
    }

    public Snapshot active(CurrentUser me) {
        return rooms.active(me.userId()).map(id -> detail(me,id)).orElse(null);
    }

    public Snapshot change(CurrentUser me, long id, String action) {
        Room room = require(id,true);
        List<Member> before = rooms.members(id);
        Member self = member(before,me.userId());
        if (room.endedAt()!=null) return snapshot(me,room,before);
        if ("EXPIRED".equals(self.state()) && ("join".equals(action) || "decline".equals(action)))
            throw conflict("INVITATION_EXPIRED");
        boolean notify = true;
        switch (action) {
            case "join" -> {
                if (self.owns(me)) return snapshot(me,room,before);
                if (!self.state().equals("INVITED")) throw conflict("INVALID_CALL_STATE");
                if (rooms.direct(room.conversationId()) && (!calls.lockUsers(me.userId(), room.callerId())
                        || !calls.friends(me.userId(), room.callerId()))) throw missing();
                if (joined(before)>=MAX_PEERS) throw conflict("ROOM_FULL");
                if (rooms.busy(me.userId())) throw conflict("CALLER_BUSY");
                if (!rooms.join(id,me)) throw conflict("INVITATION_EXPIRED");
            }
            case "decline" -> {
                if (!self.state().equals("INVITED")) throw conflict("INVALID_CALL_STATE");
                rooms.leave(id,me.userId(),true);
            }
            case "leave" -> {
                if (!self.owns(me)) throw conflict("INVALID_CALL_STATE");
                rooms.leave(id,me.userId(),false);
            }
            case "heartbeat", "connected" -> {
                if (!self.owns(me)) throw conflict("INVALID_CALL_STATE");
                boolean ready = "connected".equals(action);
                rooms.ping(id,me.userId(),ready);
                notify = ready && !self.mediaReady();
                if (ready && room.connectedAt()==null && before.stream().anyMatch(p ->
                        p.userId()!=self.userId() && p.mediaReady() && p.state().equals("JOINED"))) {
                    rooms.connected(id);
                }
            }
            default -> throw CallService.invalid();
        }
        if (!notify) return snapshot(me,room,before);
        var after = rooms.members(id);
        boolean alone = joined(after)<2;
        if (alone && (room.connectedAt()!=null || joined(after)==0 || "leave".equals(action)
                || after.stream().noneMatch(p -> "INVITED".equals(p.state())))) {
            rooms.finish(id,room.connectedAt()!=null ? "ENDED" :
                    "decline".equals(action) ? "REJECTED" : "CANCELLED");
        }
        Room updated = require(id,false);
        if (updated.endedAt() != null) events.publishEvent(new RoomAlert(id, 0, true));
        else if ("join".equals(action) || "decline".equals(action)) {
            events.publishEvent(new RoomAlert(id, me.userId(), true));
        }
        notifyRoom(updated,before,"room.changed");
        return snapshot(me,updated,rooms.members(id));
    }

    public void signal(CurrentUser me,long id,Signal data) {
        if (data==null || data.target()<=0 || data.target()==me.userId() || data.kind()==null
                || !Set.of("OFFER","ANSWER","ICE").contains(data.kind()) || data.payload()==null
                || data.payload().isBlank() || data.payload().length()>48000) throw CallService.invalid();
        Room room = require(id,false);
        if (room.endedAt()!=null) throw missing();
        var people = rooms.members(id);
        if (!member(people,me.userId()).owns(me)) throw missing();
        var target = member(people,data.target());
        if (!"JOINED".equals(target.state()) || target.sessionId()==null) throw missing();
        var peer = new CurrentUser(target.userId(), UUID.fromString(target.sessionId()));
        var frame = Map.of("roomId",Long.toString(id),"sender",me.userId().toString(),
                "kind",data.kind(),"payload",data.payload());
        events.publishEvent(new CallService.Delivery(List.of(),peer,RealtimeEvent.of("room.signal",frame)));
    }

    public CursorPage<Entry> history(long user,long chat,String cursor,int limit) {
        chats.requireMember(user,chat);
        if (limit<1) throw CallService.invalid();
        int size = Math.min(limit,50);
        var page = rooms.history(user,chat,ActivityCursor.parse(cursor),size+1);
        if (page.size()<=size) return CursorPage.of(page,null);
        Entry last = page.get(size-1);
        return CursorPage.of(page.subList(0,size), ActivityCursor.encode(last.createdAt(),Long.parseLong(last.callId())));
    }

    @Scheduled(fixedDelay = 5000)
    public void expire() {
        for (long id : rooms.expired()) {
            Room room = require(id,true);
            if (room.endedAt()!=null) continue;
            var before = rooms.members(id);
            int removed = rooms.evict(id);
            var after = rooms.members(id);
            long count = joined(after);
            if (room.connectedAt()==null || count<2) {
                rooms.finish(id,room.connectedAt()!=null ? "ENDED" : count<2 ? "MISSED" : "FAILED");
            } else if (removed==0) continue;
            notifyRoom(require(id,false),before,"room.changed");
        }
    }

    private Room require(long id, boolean lock) {
        return rooms.room(id,lock).orElseThrow(RoomService::missing);
    }

    private static Member member(List<Member> members,long user) {
        return members.stream().filter(p -> p.userId()==user).findFirst().orElseThrow(RoomService::missing);
    }

    private static long joined(List<Member> members) {
        return members.stream().filter(p -> "JOINED".equals(p.state())).count();
    }

    private static Snapshot snapshot(CurrentUser me,Room room,List<Member> members) {
        Member self = member(members,me.userId());
        var active = members.stream().filter(p -> "JOINED".equals(p.state()))
                .map(p -> new Participant(Long.toString(p.userId()),p.displayName(),p.avatarFileId())).toList();
        String name = room.title()!=null ? room.title() : members.stream().filter(p -> p.userId()!=me.userId())
                .map(Member::displayName).findFirst().orElse(room.callerName());
        return new Snapshot(Long.toString(room.id()),Long.toString(room.conversationId()),
                Long.toString(room.callerId()),name,room.media(),room.status(),self.state(),self.owns(me),
                room.createdAt().toInstant(ZoneOffset.UTC),
                room.connectedAt()==null ? null : room.connectedAt().toInstant(ZoneOffset.UTC),active);
    }

    private void notifyRoom(Room room,List<Member> people,String type) {
        var frame = Map.of("roomId",Long.toString(room.id()),"conversationId",Long.toString(room.conversationId()),
                "status",room.status(),"callerId",Long.toString(room.callerId()));
        events.publishEvent(new CallService.Delivery(people.stream().map(Member::userId).toList(),
                null,RealtimeEvent.of(type,frame)));
    }

    private static ApiException missing() {
        return new ApiException(HttpStatus.NOT_FOUND,"NOT_FOUND","Không tìm thấy phòng gọi.");
    }

    private static ApiException conflict(String code) {
        return new ApiException(HttpStatus.CONFLICT,code,"Không thể tham gia cuộc gọi.");
    }
}
