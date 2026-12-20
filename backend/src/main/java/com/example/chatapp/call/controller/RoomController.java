package com.example.chatapp.call.controller;

import com.example.chatapp.call.repository.RoomRepository.Entry;
import com.example.chatapp.call.service.RoomService;
import com.example.chatapp.call.service.RoomService.Snapshot;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.security.CurrentUser;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1")
@RequiredArgsConstructor
public class RoomController {
    private final RoomService rooms;
    public record Start(long conversationId, String media, UUID clientCallId) {}

    @PostMapping("/call-rooms")
    public Snapshot start(@AuthenticationPrincipal CurrentUser user,@RequestBody Start body) {
        return rooms.start(user,body.conversationId(),body.media(),body.clientCallId());
    }

    @GetMapping("/call-rooms/active")
    public java.util.Map<String,Object> active(@AuthenticationPrincipal CurrentUser user) {
        var room = rooms.active(user);
        return room==null ? java.util.Map.of() : java.util.Map.of("room",room);
    }

    @GetMapping("/call-rooms/{id}")
    public Snapshot detail(@AuthenticationPrincipal CurrentUser user,@PathVariable long id) {
        return rooms.detail(user,id);
    }

    @PostMapping("/call-rooms/{id}/{action:join|decline|leave|heartbeat|connected}")
    public Snapshot change(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@PathVariable String action) {
        return rooms.change(user,id,action);
    }

    @PostMapping("/call-rooms/{id}/signal")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void signal(@AuthenticationPrincipal CurrentUser user,@PathVariable long id,@RequestBody RoomService.Signal body) {
        rooms.signal(user,id,body);
    }

    @GetMapping("/conversations/{chat}/call-history")
    public CursorPage<Entry> history(@AuthenticationPrincipal CurrentUser user,@PathVariable long chat,
            @RequestParam(required=false) String cursor,@RequestParam(defaultValue="30") int limit) {
        return rooms.history(user.userId(),chat,cursor,limit);
    }
}
