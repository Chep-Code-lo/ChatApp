package com.example.chatapp.group;

import com.example.chatapp.auth.service.PasswordService.AccountDisabled;
import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.group.dto.GroupDtos.Detail;
import com.example.chatapp.group.dto.GroupDtos.Invite;
import com.example.chatapp.group.dto.GroupDtos.Summary;
import com.example.chatapp.group.dto.GroupDtos;
import com.example.chatapp.group.dto.GroupEventDtos;
import com.example.chatapp.group.entity.GroupConversation;
import com.example.chatapp.group.entity.GroupInviteLink;
import com.example.chatapp.group.entity.GroupMember;
import com.example.chatapp.group.entity.GroupMemberId;
import com.example.chatapp.media.service.MediaAttachmentService;
import com.example.chatapp.group.repository.GroupConversationRepository;
import com.example.chatapp.group.repository.GroupInviteRepository;
import com.example.chatapp.group.repository.GroupMemberRepository;
import com.example.chatapp.group.repository.GroupReferenceRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.context.event.EventListener;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class GroupService {
    private static final int MAX_MEMBERS = 256;

    private final GroupConversationRepository conversations;
    private final GroupMemberRepository members;
    private final GroupInviteRepository invites;
    private final GroupEvents events;
    private final MediaAttachmentService files;
    private final GroupReferenceRepository references;
    private final SecureRandom random = new SecureRandom();

    public GroupService(GroupConversationRepository conversations, GroupMemberRepository members,
                        GroupInviteRepository invites, GroupEvents events,
                        MediaAttachmentService files, GroupReferenceRepository references) {
        this.conversations = conversations;
        this.members = members;
        this.invites = invites;
        this.events = events;
        this.files = files;
        this.references = references;
    }

    @Transactional
    public Detail create(long userId, String name, List<Long> requestedIds, Long avatarFileId) {
        String title = normalizedName(name);
        List<Long> memberIds = requestedIds.stream().distinct().filter(id -> id != userId).toList();
        if (memberIds.size() < 2) throw bad("Chọn ít nhất hai thành viên khác.");
        if (memberIds.size() + 1 > MAX_MEMBERS) throw conflict("GROUP_FULL", "Nhóm đã đủ thành viên.");
        if (!references.lockActiveUser(userId)) throw missingGroup();
        requireFriends(userId, memberIds);

        GroupConversation group = conversations.saveAndFlush(new GroupConversation(title, userId));
        members.save(new GroupMember(group.getId(), userId, GroupMember.Role.OWNER));
        members.saveAll(memberIds.stream()
                .map(memberId -> new GroupMember(group.getId(), memberId, GroupMember.Role.MEMBER)).toList());
        if (avatarFileId != null) attachAvatar(group, userId, avatarFileId);
        Set<Long> participants = new HashSet<>(memberIds);
        participants.add(userId);
        events.joined(group.getId(), participants);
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
        GroupPage page = GroupPage.of("members:" + userId + ":" + groupId, cursor, limit, 0);
        var rows = members.findMemberPage(groupId, page.position(), PageRequest.of(0, page.size() + 1))
                .stream().map(GroupDtos.MemberView::toDto).toList();
        return page.result(rows, GroupDtos.Member::userId);
    }

    @Transactional
    public void addMembers(long userId, long groupId, List<Long> requestedIds) {
        lockGroup(groupId, userId);
        requireManager(activeMember(groupId, userId));
        if (requestedIds.contains(userId)) {
            throw forbidden("Không thể thêm chính mình vào nhóm.");
        }

        List<Long> memberIds = requestedIds.stream().distinct().toList();
        requireFriends(userId, memberIds);
        if (memberIds.size() >= MAX_MEMBERS) {
            throw conflict("GROUP_FULL", "Nhóm đã đủ thành viên.");
        }

        Map<Long, GroupMember> existing = members.lockExistingMembers(groupId, memberIds).stream()
                .collect(Collectors.toMap(GroupMember::getUserId, Function.identity()));
        var added = memberIds.stream().filter(id -> !existing.containsKey(id) || !existing.get(id).isActive())
                .collect(Collectors.toSet());
        if (added.isEmpty()) return;
        Set<Long> previous = members.activeIds(groupId);
        if (previous.size() + added.size() > MAX_MEMBERS)
            throw conflict("GROUP_FULL", "Nhóm đã đủ thành viên.");

        for (Long id : added) {
            GroupMember member = existing.get(id);
            if (member == null) members.save(new GroupMember(groupId, id, GroupMember.Role.MEMBER));
            else member.rejoin();
        }
        conversations.touchUpdatedAt(groupId);
        var newMembers = members.findAddedMembers(groupId, added).stream().map(GroupDtos.MemberView::toDto).toList();
        notifyAdded(groupId, userId, previous, newMembers);
        events.joined(groupId, added);
    }

    @Transactional
    public void removeMember(long userId, long groupId, long memberId) {
        lockGroup(groupId, userId);
        GroupMember actor = activeMember(groupId, userId);
        requireManager(actor);
        GroupMember target = activeMember(groupId, memberId);
        if (memberId == userId || target.getRole() == GroupMember.Role.OWNER
                || (actor.getRole() == GroupMember.Role.ADMIN && target.getRole() == GroupMember.Role.ADMIN)) {
            throw forbidden("Bạn không có quyền xóa thành viên này.");
        }
        Set<Long> recipients = members.activeIds(groupId);
        target.leave(GroupMember.LeftReason.REMOVED);
        invites.revokeCreatedBy(groupId, memberId, now());
        conversations.touchUpdatedAt(groupId);
        events.send(recipients, "group.member.removed",
                new GroupEventDtos.MemberRemoved(groupId, memberId, GroupMember.LeftReason.REMOVED));
    }

    // Synchronous listener: membership, invites and the disabled account commit together.
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void leaveGroups(AccountDisabled event) {
        for (long groupId : references.lockJoinedGroups(event.userId())) leave(event.userId(), groupId);
    }

    @Transactional
    public void leave(long userId, long groupId) {
        GroupConversation group = lockGroup(groupId, userId);
        GroupMember member = activeMember(groupId, userId);
        Set<Long> recipients = members.activeIds(groupId);
        if (member.getRole() == GroupMember.Role.OWNER && recipients.size() > 1)
            throw conflict("OWNER_MUST_TRANSFER", "Chủ nhóm phải chuyển quyền trước khi rời nhóm.");

        member.leave(GroupMember.LeftReason.LEFT);
        if (member.getRole() == GroupMember.Role.OWNER) {
            group.close();
            invites.revokeAllForGroup(groupId, now());
            notifyUpdated(group, recipients);
        } else {
            invites.revokeCreatedBy(groupId, userId, now());
            conversations.touchUpdatedAt(groupId);
        }
        events.send(recipients, "group.member.removed",
                new GroupEventDtos.MemberRemoved(groupId, userId, GroupMember.LeftReason.LEFT));
    }

    @Transactional
    public Detail rename(long userId, long groupId, String name) {
        GroupConversation group = lockGroup(groupId, userId);
        requireManager(activeMember(groupId, userId));
        String title = normalizedName(name);
        if (!title.equals(group.getTitle())) {
            group.rename(title);
            notifyUpdated(group, members.activeIds(groupId));
        }
        return detail(userId, groupId);
    }

    @Transactional
    public Detail setAvatar(long userId, long groupId, long fileId) {
        GroupConversation group = lockGroup(groupId, userId);
        requireManager(activeMember(groupId, userId));
        if (!Long.valueOf(fileId).equals(group.getAvatarFileId())) {
            attachAvatar(group, userId, fileId);
            notifyUpdated(group, members.activeIds(groupId));
        }
        return detail(userId, groupId);
    }

    @Transactional
    public void deleteAvatar(long userId, long groupId) {
        GroupConversation group = lockGroup(groupId, userId);
        requireManager(activeMember(groupId, userId));
        if (group.getAvatarFileId() != null) {
            Long old = group.getAvatarFileId();
            group.setAvatarFileId(null);
            files.releaseImage(old);
            notifyUpdated(group, members.activeIds(groupId));
        }
    }

    @Transactional
    public Detail changeRole(long userId, long groupId, long memberId, GroupMember.Role role) {
        lockGroup(groupId, userId);
        if (activeMember(groupId, userId).getRole() != GroupMember.Role.OWNER)
            throw forbidden("Chỉ chủ nhóm được đổi vai trò.");
        if (role == null || role == GroupMember.Role.OWNER)
            throw bad("Không thể cấp OWNER bằng API này.");
        GroupMember target = activeMember(groupId, memberId);
        if (target.getRole() == GroupMember.Role.OWNER)
            throw forbidden("Không thể đổi vai trò thành viên này.");
        if (target.getRole() != role) {
            target.setRole(role);
            if (role == GroupMember.Role.MEMBER) invites.revokeCreatedBy(groupId, memberId, now());
            conversations.touchUpdatedAt(groupId);
            notifyRole(groupId, target, members.activeIds(groupId));
        }
        return detail(userId, groupId);
    }

    @Transactional
    public Detail transferOwnership(long userId, long groupId, long newOwnerId) {
        if (references.lockActivePair(userId, newOwnerId).size() != 2)
            throw bad("Chủ mới phải có tài khoản đang hoạt động.");
        lockGroup(groupId, userId);
        GroupMember owner = activeMember(groupId, userId);
        if (owner.getRole() != GroupMember.Role.OWNER)
            throw forbidden("Chỉ chủ nhóm được chuyển quyền.");
        GroupMember nextOwner = members.lockMember(groupId, newOwnerId).orElseThrow(this::missingGroup);
        if (!nextOwner.isActive() || newOwnerId == userId)
            throw bad("Chủ mới phải là thành viên khác.");

        owner.setRole(GroupMember.Role.ADMIN);
        members.flush();
        nextOwner.setRole(GroupMember.Role.OWNER);
        conversations.touchUpdatedAt(groupId);
        var recipients = members.activeIds(groupId);
        notifyRole(groupId, owner, recipients);
        notifyRole(groupId, nextOwner, recipients);
        return detail(userId, groupId);
    }

    @Transactional
    public Invite createInvite(long userId, long groupId, int expiryHours) {
        lockGroup(groupId, userId);
        requireManager(activeMember(groupId, userId));
        if (expiryHours < 1 || expiryHours > 168)
            throw bad("Link mời phải có thời hạn từ 1 đến 168 giờ.");
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        LocalDateTime createdAt = now();
        GroupInviteLink saved = invites.saveAndFlush(
                new GroupInviteLink(groupId, hash(token), userId, createdAt, createdAt.plusHours(expiryHours)));
        return new Invite(saved.getId(), token, saved.getExpiresAt());
    }

    @Transactional
    public void revokeInvite(long userId, long groupId, long inviteId) {
        lockGroup(groupId, userId);
        requireManager(activeMember(groupId, userId));
        invites.lockInvite(groupId, inviteId).filter(link -> link.active(now()))
                .orElseThrow(this::invalidInvite).revoke();
    }

    // The token lookup precedes the group lock. Read the latest membership after waiting for that lock.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public GroupDtos.JoinResult join(long userId, String token) {
        if (!references.lockActiveUser(userId)) throw missingGroup();
        String tokenHash = hash(token);
        long groupId = invites.findConversationIdByTokenHash(tokenHash).orElseThrow(this::invalidInvite);
        GroupConversation group = conversations.lockGroup(groupId).orElseThrow(this::missingGroup);
        // Closing a group also revokes its links. Report GROUP_CLOSED for a known token in that group.
        requireOpen(group);
        var link = invites.lockByTokenHash(tokenHash).filter(i -> i.getConversationId() == groupId && i.active(now()))
                .orElseThrow(this::invalidInvite);
        GroupMember existing = members.lockMember(groupId, userId).orElse(null);
        if (existing != null && existing.isActive()) return new GroupDtos.JoinResult(detail(userId, groupId), false);
        if (existing != null && existing.wasRemoved())
            throw forbidden("Hãy liên hệ quản trị viên để được thêm lại vào nhóm.");
        Set<Long> previous = members.activeIds(groupId);
        if (previous.size() >= MAX_MEMBERS) throw conflict("GROUP_FULL", "Nhóm đã đủ thành viên.");
        if (existing == null) members.save(new GroupMember(groupId, userId, GroupMember.Role.MEMBER));
        else existing.rejoin();
        conversations.touchUpdatedAt(groupId);
        Detail result = detail(userId, groupId);
        notifyAdded(groupId, link.getCreatedBy(), previous,
                result.members().stream().filter(m -> m.userId() == userId).toList());
        events.joined(groupId, Set.of(userId));
        return new GroupDtos.JoinResult(result, true);
    }

    private void notifyAdded(long groupId, long addedBy, Set<Long> previous, List<GroupDtos.Member> added) {
        for (var member : added) {
            var data = new GroupEventDtos.Member(member.userId(), member.displayName(), member.avatarFileId(), member.role());
            events.send(previous, "group.member.added", new GroupEventDtos.MemberAdded(groupId, data, addedBy));
        }
    }

    private void notifyUpdated(GroupConversation group, Set<Long> recipients) {
        events.send(recipients, "group.updated", new GroupEventDtos.GroupUpdated(group.getId(), group.getTitle(),
                group.getAvatarFileId(), group.getStatus()));
    }

    private void notifyRole(long groupId, GroupMember member, Set<Long> recipients) {
        events.send(recipients, "group.member.role.updated",
                new GroupEventDtos.RoleUpdated(groupId, member.getUserId(), member.getRole()));
    }

    private void attachAvatar(GroupConversation group, long userId, long fileId) {
        Long old = group.getAvatarFileId();
        group.setAvatarFileId(files.attachOwnedImage(userId, fileId));
        if (old != null) files.releaseImage(old);
    }

    private void requireFriends(long userId, List<Long> userIds) {
        if (userIds.isEmpty() || references.countActiveFriends(userId, userIds) != userIds.size())
            throw forbidden("Chỉ có thể thêm bạn bè đang hoạt động.");
    }

    private GroupConversation lockGroup(long groupId, long userId) {
        GroupConversation group = conversations.lockGroup(groupId).orElseThrow(this::missingGroup);
        if (group.getStatus() == GroupConversation.Status.CLOSED) {
            if (!members.existsById(new GroupMemberId(groupId, userId))) throw missingGroup();
            requireOpen(group);
        }
        return group;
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
            throw forbidden("Cần quyền quản trị nhóm.");
    }

    private String normalizedName(String name) {
        String normalized = name == null ? "" : name.strip();
        if (normalized.isEmpty() || normalized.codePointCount(0, normalized.length()) > 100)
            throw bad("Tên nhóm phải có từ 1 đến 100 ký tự.");
        return normalized;
    }

    private LocalDateTime now() { return LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MILLIS); }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private ApiException missingGroup() { return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy nhóm."); }
    private ApiException invalidInvite() { return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Lời mời không hợp lệ hoặc đã hết hạn."); }
    private static ApiException bad(String message) { return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", message); }
    private static ApiException forbidden(String message) { return new ApiException(HttpStatus.FORBIDDEN, "FORBIDDEN", message); }
    private static ApiException conflict(String code, String message) { return new ApiException(HttpStatus.CONFLICT, code, message); }
}
