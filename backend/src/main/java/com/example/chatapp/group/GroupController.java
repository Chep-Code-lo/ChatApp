package com.example.chatapp.group;

import com.example.chatapp.common.dto.ApiError;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.AuthenticatedUser;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.group.dto.ContactDtos;
import com.example.chatapp.group.dto.ContactDtos.Status;
import com.example.chatapp.group.dto.GroupDtos;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
@RequestMapping("/api/v1")
public class GroupController {
    private final GroupService groups;
    private final ContactService contacts;
    private final GroupRateLimit limits;

    public GroupController(GroupService groups, ContactService contacts, GroupRateLimit limits) {
        this.groups = groups;
        this.contacts = contacts;
        this.limits = limits;
    }

    @GetMapping("/users/search")
    public CursorPage<ContactDtos.Contact> search(@AuthenticatedUser CurrentUser user, @RequestParam String keyword,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        long me = id(user);
        limits.check(me, GroupRateLimit.Action.SEARCH);
        return contacts.search(me, keyword, cursor, limit);
    }

    @GetMapping("/friends")
    public CursorPage<ContactDtos.Contact> friends(@AuthenticatedUser CurrentUser user,
            @RequestParam(required = false) String keyword, @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit) {
        return contacts.friends(id(user), keyword, cursor, limit);
    }

    @DeleteMapping("/friends/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unfriend(@AuthenticatedUser CurrentUser user, @PathVariable long userId) {
        contacts.unfriend(id(user), userId);
    }

    @PostMapping("/friend-requests")
    @ResponseStatus(HttpStatus.CREATED)
    public ContactDtos.Request request(@AuthenticatedUser CurrentUser user, @Valid @RequestBody ContactDtos.SendRequest body) {
        long me = id(user);
        limits.check(me, GroupRateLimit.Action.REQUEST);
        return contacts.request(me, body.receiverId());
    }

    @GetMapping("/friend-activity")
    public CursorPage<ContactDtos.Activity> activity(@AuthenticatedUser CurrentUser user,
            @RequestParam(defaultValue = "all") String view, @RequestParam(defaultValue = "0") long peer,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        return contacts.activity(id(user), view, peer, cursor, limit);
    }

    @GetMapping("/friend-requests")
    public CursorPage<ContactDtos.Request> requests(@AuthenticatedUser CurrentUser user, @RequestParam String direction,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        return contacts.pending(id(user), direction, cursor, limit);
    }

    @PostMapping("/friend-requests/{requestId}/accept")
    public ContactDtos.Request accept(@AuthenticatedUser CurrentUser user, @PathVariable long requestId) {
        return contacts.respond(id(user), requestId, Status.ACCEPTED);
    }

    @PostMapping("/friend-requests/{requestId}/reject")
    public ContactDtos.Request reject(@AuthenticatedUser CurrentUser user, @PathVariable long requestId) {
        return contacts.respond(id(user), requestId, Status.REJECTED);
    }

    @DeleteMapping("/friend-requests/{requestId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@AuthenticatedUser CurrentUser user, @PathVariable long requestId) {
        contacts.respond(id(user), requestId, Status.CANCELLED);
    }

    @PostMapping("/groups")
    @ResponseStatus(HttpStatus.CREATED)
    public GroupDtos.Detail create(@AuthenticatedUser CurrentUser user, @Valid @RequestBody GroupDtos.Create body) {
        return groups.create(id(user), body.name(), body.memberIds(), body.avatarFileId());
    }

    @GetMapping("/groups/{conversationId}")
    public GroupDtos.Detail detail(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId) {
        return groups.detail(id(user), conversationId);
    }

    @GetMapping("/groups/{conversationId}/members")
    public CursorPage<GroupDtos.Member> members(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId,
            @RequestParam(required = false) String cursor, @RequestParam(defaultValue = "20") int limit) {
        return groups.memberPage(id(user), conversationId, cursor, limit);
    }

    @PostMapping("/groups/{conversationId}/members")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void addMembers(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId,
                           @Valid @RequestBody GroupDtos.AddMembers body) {
        groups.addMembers(id(user), conversationId, body.userIds());
    }

    @DeleteMapping("/groups/{conversationId}/members/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeMember(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId, @PathVariable long userId) {
        groups.removeMember(id(user), conversationId, userId);
    }

    @PostMapping("/groups/{conversationId}/leave")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId) {
        groups.leave(id(user), conversationId);
    }

    @PatchMapping("/groups/{conversationId}")
    public GroupDtos.Detail rename(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId,
                                   @Valid @RequestBody GroupDtos.Rename body) {
        return groups.rename(id(user), conversationId, body.name());
    }

    @PutMapping("/groups/{conversationId}/avatar")
    public GroupDtos.Detail avatar(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId,
                                   @Valid @RequestBody GroupDtos.Avatar body) {
        return groups.setAvatar(id(user), conversationId, body.fileId());
    }

    @DeleteMapping("/groups/{conversationId}/avatar")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAvatar(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId) {
        groups.deleteAvatar(id(user), conversationId);
    }

    @PatchMapping("/groups/{conversationId}/members/{userId}/role")
    public GroupDtos.Detail role(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId,
                                 @PathVariable long userId, @Valid @RequestBody GroupDtos.ChangeRole body) {
        return groups.changeRole(id(user), conversationId, userId, body.role());
    }

    @PostMapping("/groups/{conversationId}/ownership-transfer")
    public GroupDtos.Detail transfer(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId,
                                     @Valid @RequestBody GroupDtos.Transfer body) {
        return groups.transferOwnership(id(user), conversationId, body.newOwnerId());
    }

    @PostMapping("/groups/{conversationId}/invite-links")
    @ResponseStatus(HttpStatus.CREATED)
    public GroupDtos.Invite createInvite(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId,
                                         @Valid @RequestBody GroupDtos.CreateInvite body) {
        return groups.createInvite(id(user), conversationId, body.hours());
    }

    @DeleteMapping("/groups/{conversationId}/invite-links/{inviteId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@AuthenticatedUser CurrentUser user, @PathVariable long conversationId, @PathVariable long inviteId) {
        groups.revokeInvite(id(user), conversationId, inviteId);
    }

    @PostMapping("/groups/join")
    public ResponseEntity<GroupDtos.Detail> join(@AuthenticatedUser CurrentUser user, @Valid @RequestBody GroupDtos.Join body) {
        long me = id(user);
        limits.check(me, GroupRateLimit.Action.JOIN);
        var result = groups.join(me, body.inviteToken());
        return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK).body(result.detail());
    }

    private static long id(CurrentUser user) {
        if (user == null) throw new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Vui lòng đăng nhập.");
        return user.userId();
    }

    @ExceptionHandler(GroupRateLimit.Exceeded.class)
    ResponseEntity<ApiError> rateLimited(GroupRateLimit.Exceeded error) {
        return ResponseEntity.status(error.getStatus()).header(HttpHeaders.RETRY_AFTER, Long.toString(error.retryAfter))
                .body(ApiError.of(error.getCode(), error.getMessage()));
    }

    @ExceptionHandler({MissingServletRequestParameterException.class, MethodArgumentTypeMismatchException.class,
            HttpMessageNotReadableException.class})
    @ResponseStatus(HttpStatus.BAD_REQUEST)
    ApiError invalidInput() {
        return ApiError.of("VALIDATION_ERROR", "Dữ liệu đầu vào không hợp lệ.");
    }
}
