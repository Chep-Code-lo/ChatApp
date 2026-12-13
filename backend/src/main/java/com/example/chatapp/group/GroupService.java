package com.example.chatapp.group;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.group.dto.GroupDtos;
import com.example.chatapp.group.dto.GroupDtos.Detail;
import com.example.chatapp.group.dto.GroupDtos.Invite;
import com.example.chatapp.group.dto.GroupDtos.Message;
import com.example.chatapp.group.dto.GroupDtos.Summary;
import com.example.chatapp.group.entity.GroupAvatarFile;
import com.example.chatapp.group.entity.GroupConversation;
import com.example.chatapp.group.entity.GroupInviteLink;
import com.example.chatapp.group.entity.GroupMember;
import com.example.chatapp.group.entity.GroupMessage;
import com.example.chatapp.group.repository.GroupAvatarRepository;
import com.example.chatapp.group.repository.GroupConversationRepository;
import com.example.chatapp.group.repository.GroupInviteRepository;
import com.example.chatapp.group.repository.GroupMemberRepository;
import com.example.chatapp.group.repository.GroupMessageRepository;
import com.example.chatapp.group.repository.GroupReferenceRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.Instant;
import java.time.DateTimeException;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GroupService {
    private static final int MAX_MEMBERS = 256;

    private final GroupConversationRepository conversations;
    private final GroupMemberRepository members;
    private final GroupInviteRepository invites;
    private final GroupMessageRepository messages;
    private final GroupAvatarRepository files;
    private final GroupReferenceRepository references;
    private final SecureRandom random = new SecureRandom();

    public GroupService(GroupConversationRepository conversations, GroupMemberRepository members,
                        GroupInviteRepository invites, GroupMessageRepository messages,
                        GroupAvatarRepository files, GroupReferenceRepository references) {
        this.conversations = conversations;
        this.members = members;
        this.invites = invites;
        this.messages = messages;
        this.files = files;
        this.references = references;
    }

    @Transactional(readOnly = true)
    public CursorPage<Summary> groupPage(long userId, String cursor, int limit) {
        if (limit < 1) throw bad("VALIDATION_ERROR", "limit phải lớn hơn 0.");
        int pageSize = Math.min(limit, 50);
        GroupCursor decoded = cursor == null ? null : decodeGroupCursor(cursor);
        List<Summary> page = conversations.findGroupPage(userId,
                        decoded == null ? null : decoded.updatedAt(), decoded == null ? 0 : decoded.id(),
                        PageRequest.of(0, pageSize + 1))
                .stream().map(GroupDtos.SummaryView::toDto).toList();
        List<Summary> items = page.subList(0, Math.min(pageSize, page.size()));
        String next = page.size() <= pageSize ? null : encodeGroupCursor(items.getLast());
        return CursorPage.of(items, next);
    }

    @Transactional
    public Detail create(long userId, String name, List<Long> requestedIds, Long avatarFileId) {
        String title = normalizedName(name);
        List<Long> memberIds = requestedIds.stream().distinct().filter(id -> id != userId).toList();
        if (memberIds.size() < 2) throw bad("TOO_FEW_MEMBERS", "Chọn ít nhất hai thành viên khác.");
        if (memberIds.size() + 1 > MAX_MEMBERS) throw conflict("GROUP_FULL", "Nhóm đã đủ thành viên.");
        requireFriends(userId, memberIds);

        GroupConversation group = conversations.saveAndFlush(new GroupConversation(title, userId));
        members.save(new GroupMember(group.getId(), userId, GroupMember.Role.OWNER));
        members.saveAll(memberIds.stream()
                .map(memberId -> new GroupMember(group.getId(), memberId, GroupMember.Role.MEMBER)).toList());
        if (avatarFileId != null) attachAvatar(group, userId, avatarFileId);
        return detail(userId, group.getId());
    }

    @Transactional(readOnly = true)
    public Detail detail(long userId, long groupId) {
        GroupConversation group = conversations.lockForRead(groupId).orElseThrow(this::missingGroup);
        GroupMember viewer = members.findActiveMember(groupId, userId).orElseThrow(this::missingGroup);
        Summary summary = conversations.findMemberSummary(groupId, userId)
                .map(GroupDtos.SummaryView::toDto).orElseThrow(this::missingGroup);
        List<GroupDtos.Member> groupMembers = members.findActiveMembers(groupId, PageRequest.of(0, MAX_MEMBERS))
                .stream().map(GroupDtos.MemberView::toDto).toList();
        List<GroupDtos.InviteSummary> activeInvites = viewer.getRole() == GroupMember.Role.MEMBER
                ? List.of()
                : invites.findActiveForGroup(groupId, now()).stream()
                        .map(link -> new GroupDtos.InviteSummary(link.getId(), link.getExpiresAt(), link.getCreatedBy()))
                        .toList();
        return new Detail(summary, groupMembers, groupId, group.getTitle(), group.getStatus(),
                group.getAvatarFileId(), activeInvites);
    }

    @Transactional(readOnly = true)
    public CursorPage<GroupDtos.Member> memberPage(long userId, long groupId, String cursor, int limit) {
        conversations.lockForRead(groupId).orElseThrow(this::missingGroup);
        members.findActiveMember(groupId, userId).orElseThrow(this::missingGroup);
        if (limit < 1) throw bad("VALIDATION_ERROR", "limit phải lớn hơn 0.");
        int pageSize = Math.min(limit, 50);
        long after = cursor == null ? 0 : decodeMemberCursor(cursor, groupId);
        List<GroupDtos.Member> page = members.findMemberPage(groupId, after, PageRequest.of(0, pageSize + 1))
                .stream().map(GroupDtos.MemberView::toDto).toList();
        List<GroupDtos.Member> items = page.subList(0, Math.min(pageSize, page.size()));
        String next = page.size() <= pageSize ? null
                : encodeMemberCursor(groupId, items.getLast().userId());
        return CursorPage.of(items, next);
    }

    @Transactional
    public void addMembers(long userId, long groupId, List<Long> requestedIds) {
        GroupConversation group = lockGroup(groupId);
        requireManager(activeMember(groupId, userId));
        requireOpen(group);
        List<Long> memberIds = requestedIds.stream().distinct().filter(id -> id != userId).toList();
        if (memberIds.isEmpty()) return;
        requireFriends(userId, memberIds);

        Map<Long, GroupMember> existing = members.lockExistingMembers(groupId, memberIds).stream()
                .collect(Collectors.toMap(GroupMember::getUserId, Function.identity()));
        long addedCount = memberIds.stream()
                .filter(id -> !existing.containsKey(id) || !existing.get(id).isActive()).count();
        if (members.countActiveMembers(groupId) + addedCount > MAX_MEMBERS)
            throw conflict("GROUP_FULL", "Nhóm đã đủ thành viên.");

        for (Long memberId : memberIds) {
            GroupMember existingMember = existing.get(memberId);
            if (existingMember == null) members.save(new GroupMember(groupId, memberId, GroupMember.Role.MEMBER));
            else if (!existingMember.isActive()) existingMember.rejoin();
        }
        conversations.touchUpdatedAt(group.getId());
    }

    @Transactional
    public void removeMember(long userId, long groupId, long memberId) {
        lockGroup(groupId);
        GroupMember actor = activeMember(groupId, userId);
        requireManager(actor);
        GroupMember target = members.lockMember(groupId, memberId).orElseThrow(this::missingGroup);
        if (!target.isActive()) throw missingGroup();
        if (memberId == userId || target.getRole() == GroupMember.Role.OWNER
                || (actor.getRole() == GroupMember.Role.ADMIN && target.getRole() == GroupMember.Role.ADMIN)) {
            throw forbidden("REMOVE_MEMBER_FORBIDDEN", "Bạn không có quyền xóa thành viên này.");
        }
        target.leave(GroupMember.LeftReason.REMOVED);
        invites.revokeCreatedBy(groupId, memberId, now());
        conversations.touchUpdatedAt(groupId);
    }

    @Transactional
    public void leave(long userId, long groupId) {
        lockGroup(groupId);
        GroupMember member = activeMember(groupId, userId);
        if (member.getRole() == GroupMember.Role.OWNER && members.countActiveMembers(groupId) > 1)
            throw conflict("OWNER_MUST_TRANSFER", "Chủ nhóm phải chuyển quyền trước khi rời nhóm.");

        member.leave(GroupMember.LeftReason.LEFT);
        invites.revokeCreatedBy(groupId, userId, now());
        if (member.getRole() == GroupMember.Role.OWNER) {
            conversations.closeGroup(groupId);
            invites.revokeAllForGroup(groupId, now());
        } else {
            conversations.touchUpdatedAt(groupId);
        }
    }

    @Transactional
    public void rename(long userId, long groupId, String name) {
        GroupConversation group = lockGroup(groupId);
        requireManager(activeMember(groupId, userId));
        requireOpen(group);
        group.rename(normalizedName(name));
    }

    @Transactional
    public void setAvatar(long userId, long groupId, long fileId) {
        GroupConversation group = lockGroup(groupId);
        requireManager(activeMember(groupId, userId));
        requireOpen(group);
        attachAvatar(group, userId, fileId);
    }

    @Transactional
    public void deleteAvatar(long userId, long groupId) {
        GroupConversation group = lockGroup(groupId);
        requireManager(activeMember(groupId, userId));
        group.setAvatarFileId(null);
    }

    @Transactional
    public void changeRole(long userId, long groupId, long memberId, GroupMember.Role role) {
        lockGroup(groupId);
        if (activeMember(groupId, userId).getRole() != GroupMember.Role.OWNER)
            throw forbidden("OWNER_REQUIRED", "Chỉ chủ nhóm được đổi vai trò.");
        if (role == GroupMember.Role.OWNER)
            throw bad("INVALID_ROLE", "Không thể cấp OWNER bằng API này.");
        GroupMember target = members.lockMember(groupId, memberId).orElseThrow(this::missingGroup);
        if (!target.isActive()) throw missingGroup();
        if (target.getRole() == GroupMember.Role.OWNER)
            throw forbidden("ROLE_CHANGE_FORBIDDEN", "Không thể đổi vai trò thành viên này.");
        target.setRole(role);
    }

    @Transactional
    public void transferOwnership(long userId, long groupId, long newOwnerId) {
        lockGroup(groupId);
        GroupMember owner = activeMember(groupId, userId);
        if (owner.getRole() != GroupMember.Role.OWNER)
            throw forbidden("OWNER_REQUIRED", "Chỉ chủ nhóm được chuyển quyền.");
        GroupMember nextOwner = members.lockMember(groupId, newOwnerId).orElseThrow(this::missingGroup);
        if (!nextOwner.isActive() || newOwnerId == userId)
            throw bad("INVALID_OWNER", "Chủ mới phải là thành viên khác.");

        owner.setRole(GroupMember.Role.ADMIN);
        members.flush();
        nextOwner.setRole(GroupMember.Role.OWNER);
    }

    @Transactional
    public Invite createInvite(long userId, long groupId, int expiryHours) {
        GroupConversation group = lockGroup(groupId);
        requireManager(activeMember(groupId, userId));
        requireOpen(group);
        if (expiryHours < 1 || expiryHours > 168)
            throw bad("VALIDATION_ERROR", "Link mời phải có thời hạn từ 1 đến 168 giờ.");
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        GroupInviteLink saved = invites.saveAndFlush(
                new GroupInviteLink(groupId, hash(token), userId, now().plusHours(expiryHours)));
        return new Invite(saved.getId(), token, saved.getExpiresAt());
    }

    @Transactional
    public void revokeInvite(long userId, long groupId, long inviteId) {
        lockGroup(groupId);
        requireManager(activeMember(groupId, userId));
        invites.lockInvite(groupId, inviteId).orElseThrow(this::invalidInvite).revoke();
    }

    @Transactional
    public GroupDtos.JoinResult join(long userId, String token) {
        if (!references.isActiveUser(userId)) throw missingGroup();
        long groupId = invites.findConversationIdByTokenHash(hash(token)).orElseThrow(this::invalidInvite);
        GroupConversation group = conversations.lockGroupForJoin(groupId).orElseThrow(this::missingGroup);
        invites.lockByTokenHash(hash(token)).filter(link -> link.active(now())).orElseThrow(this::invalidInvite);
        requireOpen(group);
        GroupMember existing = members.lockMember(groupId, userId).orElse(null);
        if (existing != null && existing.isActive()) return new GroupDtos.JoinResult(detail(userId, groupId), false);
        if (existing != null && existing.wasRemoved())
            throw forbidden("GROUP_REJOIN_FORBIDDEN", "Hãy liên hệ quản trị viên nhóm.");
        if (members.countActiveMembers(groupId) >= MAX_MEMBERS)
            throw conflict("GROUP_FULL", "Nhóm đã đủ thành viên.");
        if (existing == null) members.save(new GroupMember(groupId, userId, GroupMember.Role.MEMBER));
        else existing.rejoin();
        conversations.touchUpdatedAt(group.getId());
        return new GroupDtos.JoinResult(detail(userId, groupId), true);
    }

    @Transactional(readOnly = true)
    public List<Message> messages(long userId, long groupId, Long beforeId, int limit) {
        conversations.lockForRead(groupId).orElseThrow(this::missingGroup);
        members.findActiveMember(groupId, userId).orElseThrow(this::missingGroup);
        if (limit < 1 || (beforeId != null && beforeId < 1))
            throw bad("VALIDATION_ERROR", "Thông tin phân trang không hợp lệ.");
        return messages.page(groupId, beforeId == null ? Long.MAX_VALUE : beforeId,
                        PageRequest.of(0, Math.min(limit, 50))).stream()
                .map(this::toDto).toList();
    }

    @Transactional
    public GroupDtos.SendResult send(long userId, long groupId, UUID clientMessageId, String text) {
        GroupConversation group = lockGroup(groupId);
        activeMember(groupId, userId);
        requireOpen(group);
        references.lockActiveUser(userId);
        String body = text.strip();
        if (body.isEmpty()) throw bad("VALIDATION_ERROR", "Nội dung tin nhắn không được rỗng.");

        var previous = messages.findBySenderIdAndClientMessageId(userId, clientMessageId.toString());
        if (previous.isPresent()) {
            GroupMessage existing = previous.get();
            if (!existing.getConversationId().equals(groupId)
                    || existing.getType() != GroupMessage.Type.TEXT
                    || !body.equals(existing.getOriginalText()))
                throw conflict("CONFLICT", "Mã tin nhắn đã được dùng cho nội dung khác.");
            return new GroupDtos.SendResult(toDto(existing), false);
        }

        GroupMessage saved = messages.saveAndFlush(
                new GroupMessage(groupId, userId, clientMessageId.toString(), body));
        conversations.setLastMessage(groupId, saved.getId());
        members.incrementUnread(groupId, userId);
        return new GroupDtos.SendResult(toDto(saved), true);
    }

    @Transactional
    public void markRead(long userId, long groupId, long messageId) {
        lockGroup(groupId);
        activeMember(groupId, userId);
        if (!messages.existsByIdAndConversationId(messageId, groupId)) throw missingMessage();
        long unread = messages.countByConversationIdAndIdGreaterThanAndSenderIdNot(groupId, messageId, userId);
        members.advanceReadCursor(groupId, userId, messageId, Math.toIntExact(unread));
    }

    private void attachAvatar(GroupConversation group, long userId, long fileId) {
        GroupAvatarFile file = files.lockById(fileId)
                .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy tệp ảnh."));
        if (!file.getOwnerId().equals(userId) || file.getKind() != GroupAvatarFile.Kind.IMAGE
                || file.getStatus() != GroupAvatarFile.Status.PENDING) {
            throw bad("VALIDATION_ERROR", "Ảnh nhóm phải là ảnh đang chờ tải lên của bạn.");
        }
        file.attach(now());
        group.setAvatarFileId(fileId);
    }

    private void requireFriends(long userId, List<Long> userIds) {
        if (userIds.isEmpty() || references.countActiveFriends(userId, userIds) != userIds.size())
            throw forbidden("FORBIDDEN", "Chỉ có thể thêm bạn bè đang hoạt động.");
    }

    private GroupConversation lockGroup(long groupId) {
        return conversations.lockActiveGroup(groupId)
                .orElseThrow(this::missingGroup);
    }

    private GroupMember activeMember(long groupId, long userId) {
        return members.lockMember(groupId, userId).filter(GroupMember::isActive).orElseThrow(this::missingGroup);
    }

    private void requireOpen(GroupConversation group) {
        if (group.getStatus() == GroupConversation.Status.CLOSED)
            throw conflict("GROUP_CLOSED", "Nhóm đã đóng.");
    }

    private void requireManager(GroupMember member) {
        if (member.getRole() == GroupMember.Role.MEMBER)
            throw forbidden("FORBIDDEN", "Cần quyền quản trị nhóm.");
    }

    private String normalizedName(String name) {
        String normalized = name == null ? "" : name.strip();
        if (normalized.isEmpty() || normalized.length() > 100)
            throw bad("VALIDATION_ERROR", "Tên nhóm phải có từ 1 đến 100 ký tự.");
        return normalized;
    }

    private Message toDto(GroupMessage message) {
        return new Message(message.getId(), message.getConversationId(), message.getSenderId(),
                message.getClientMessageId(), message.getType().name(), message.getOriginalText(),
                message.getCreatedAt());
    }

    private LocalDateTime now() { return LocalDateTime.now(ZoneOffset.UTC); }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private GroupCursor decodeGroupCursor(String cursor) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split(":", -1);
            if (parts.length != 2) throw new IllegalArgumentException();
            long id = Long.parseLong(parts[1]);
            if (id < 1) throw new IllegalArgumentException();
            return new GroupCursor(LocalDateTime.ofInstant(Instant.ofEpochMilli(Long.parseLong(parts[0])), ZoneOffset.UTC), id);
        } catch (IllegalArgumentException | DateTimeException exception) {
            throw bad("VALIDATION_ERROR", "Cursor không hợp lệ.");
        }
    }

    private String encodeGroupCursor(Summary summary) {
        long updatedAt = summary.updatedAt().toInstant(ZoneOffset.UTC).toEpochMilli();
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                (updatedAt + ":" + summary.id()).getBytes(StandardCharsets.UTF_8));
    }

    private long decodeMemberCursor(String cursor, long groupId) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8).split(":", -1);
            if (parts.length != 2 || Long.parseLong(parts[0]) != groupId) throw new IllegalArgumentException();
            long after = Long.parseLong(parts[1]);
            if (after < 1) throw new IllegalArgumentException();
            return after;
        } catch (IllegalArgumentException exception) {
            throw bad("VALIDATION_ERROR", "Cursor không hợp lệ.");
        }
    }

    private String encodeMemberCursor(long groupId, long memberId) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                (groupId + ":" + memberId).getBytes(StandardCharsets.UTF_8));
    }

    private record GroupCursor(LocalDateTime updatedAt, long id) { }

    private ApiException missingGroup() { return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy nhóm."); }
    private ApiException invalidInvite() { return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Lời mời không hợp lệ hoặc đã hết hạn."); }
    private ApiException missingMessage() { return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy tin nhắn trong nhóm."); }
    private static ApiException bad(String code, String message) { return new ApiException(HttpStatus.BAD_REQUEST, code, message); }
    private static ApiException forbidden(String code, String message) { return new ApiException(HttpStatus.FORBIDDEN, code, message); }
    private static ApiException conflict(String code, String message) { return new ApiException(HttpStatus.CONFLICT, code, message); }
}
