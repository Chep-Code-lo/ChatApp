package com.example.chatapp.group;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.group.dto.GroupDtos;
import com.example.chatapp.group.dto.GroupEventDtos;
import com.example.chatapp.group.entity.GroupConversation;
import com.example.chatapp.group.entity.GroupInviteLink;
import com.example.chatapp.group.entity.GroupMember;
import com.example.chatapp.media.service.MediaAttachmentService;
import com.example.chatapp.group.repository.GroupConversationRepository;
import com.example.chatapp.group.repository.GroupInviteRepository;
import com.example.chatapp.group.repository.GroupMemberRepository;
import com.example.chatapp.group.repository.GroupReferenceRepository;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.LongStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

@ExtendWith(MockitoExtension.class)
class GroupServiceTest {
    @Mock GroupConversationRepository conversations;
    @Mock GroupMemberRepository members;
    @Mock GroupInviteRepository invites;
    @Mock GroupEvents events;
    @Mock MediaAttachmentService files;
    @Mock GroupReferenceRepository references;

    private GroupService service;

    @BeforeEach
    void createService() {
        service = new GroupService(conversations, members, invites, events, files, references);
    }

    @Test
    void rejectsBlankGroupNamesBeforeQueryingRepositories() {
        assertThatThrownBy(() -> service.create(1L, "  ", List.of(2L, 3L), null))
                .isInstanceOfSatisfying(ApiException.class, error -> {
                    assertThat(error.getStatus()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(error.getCode()).isEqualTo("VALIDATION_ERROR");
                });
        verifyNoInteractions(conversations, members, invites, events, files, references);
    }

    @Test
    void ownerCannotLeaveGroupWithOtherActiveMembers() {
        when(conversations.lockGroup(10L)).thenReturn(Optional.of(group(10L)));
        when(members.lockMember(10L, 1L)).thenReturn(Optional.of(member(10L, 1L, GroupMember.Role.OWNER)));
        when(members.activeIds(10L)).thenReturn(Set.of(1L, 2L));

        assertThatThrownBy(() -> service.leave(1L, 10L))
                .isInstanceOfSatisfying(ApiException.class, error -> {
                    assertThat(error.getStatus()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(error.getCode()).isEqualTo("OWNER_MUST_TRANSFER");
                });
        verify(members, never()).save(any());
        verify(invites, never()).revokeAllForGroup(anyLong(), any());
    }

    @Test
    void memberCannotAddAnotherMember() {
        when(conversations.lockGroup(10L)).thenReturn(Optional.of(group(10L)));
        when(members.lockMember(10L, 2L)).thenReturn(Optional.of(member(10L, 2L, GroupMember.Role.MEMBER)));

        assertThatThrownBy(() -> service.addMembers(2L, 10L, List.of(3L)))
                .isInstanceOfSatisfying(ApiException.class, error -> {
                    assertThat(error.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(error.getCode()).isEqualTo("FORBIDDEN");
                });
        verify(references, never()).countActiveFriends(anyLong(), anyCollection());
        verify(members, never()).lockExistingMembers(anyLong(), anyCollection());
    }

    @Test
    void transferDropsOldOwnerBeforeAssigningNewOwner() {
        GroupMember current = spy(member(10L, 1L, GroupMember.Role.OWNER));
        GroupMember successor = spy(member(10L, 2L, GroupMember.Role.MEMBER));
        when(conversations.lockGroup(10L)).thenReturn(Optional.of(group(10L)));
        when(members.lockMember(10L, 1L)).thenReturn(Optional.of(current));
        when(members.lockMember(10L, 2L)).thenReturn(Optional.of(successor));

        when(members.activeIds(10L)).thenReturn(Set.of(1L, 2L));
        stubDetail(current);
        when(references.lockActivePair(1L, 2L)).thenReturn(List.of(
                new com.example.chatapp.group.dto.ContactDtos.Person(1, "A", null),
                new com.example.chatapp.group.dto.ContactDtos.Person(2, "B", null)));
        service.transferOwnership(1L, 10L, 2L);
        verify(events).send(Set.of(1L, 2L), "group.member.role.updated",
                new GroupEventDtos.RoleUpdated(10L, 1L, GroupMember.Role.ADMIN));
        verify(events).send(Set.of(1L, 2L), "group.member.role.updated",
                new GroupEventDtos.RoleUpdated(10L, 2L, GroupMember.Role.OWNER));

        InOrder order = inOrder(current, members, successor);
        order.verify(current).setRole(GroupMember.Role.ADMIN);
        order.verify(members).flush();
        order.verify(successor).setRole(GroupMember.Role.OWNER);
    }

    @Test
    void removedUserGetsLastEvent() {
        when(conversations.lockGroup(10L)).thenReturn(Optional.of(group(10L)));
        when(members.lockMember(10L, 1L)).thenReturn(Optional.of(member(10L, 1L, GroupMember.Role.ADMIN)));
        var target = member(10L, 2L, GroupMember.Role.MEMBER);
        when(members.lockMember(10L, 2L)).thenReturn(Optional.of(target));
        when(members.activeIds(10L)).thenReturn(Set.of(1L, 2L, 3L));
        service.removeMember(1L, 10L, 2L);
        assertThat(target.isActive()).isFalse();
        verify(events).send(Set.of(1L, 2L, 3L), "group.member.removed",
                new GroupEventDtos.MemberRemoved(10L, 2L, GroupMember.LeftReason.REMOVED));
    }

    @Test
    void lastOwnerClosesGroupAndGetsRemovalLast() {
        when(conversations.lockGroup(10L)).thenReturn(Optional.of(group(10L)));
        when(members.lockMember(10L, 1L)).thenReturn(Optional.of(member(10L, 1L, GroupMember.Role.OWNER)));
        when(members.activeIds(10L)).thenReturn(Set.of(1L));
        service.leave(1L, 10L);
        verify(invites).revokeAllForGroup(eq(10L), any());
        InOrder order = inOrder(events);
        order.verify(events).send(Set.of(1L), "group.updated",
                new GroupEventDtos.GroupUpdated(10L, "Team", null, GroupConversation.Status.CLOSED));
        order.verify(events).send(Set.of(1L), "group.member.removed",
                new GroupEventDtos.MemberRemoved(10L, 1L, GroupMember.LeftReason.LEFT));
    }

    @Test
    void repeatedJoinDoesNotSendEvents() {
        stubInvite(24);
        var user = member(10L, 2L, GroupMember.Role.MEMBER);
        when(members.lockMember(10L, 2L)).thenReturn(Optional.of(user));
        stubDetail(user);
        assertThat(service.join(2L, "test").created()).isFalse();
        verifyNoInteractions(events);
        verify(invites, never()).findActiveForGroup(anyLong(), any());
    }

    @Test
    void expiredInviteIsHidden() {
        stubInvite(-1);
        assertError(() -> service.join(2L, "test"), "NOT_FOUND");
        verifyNoInteractions(events, members);
    }

    @Test
    void rejectsEntireBatchIfOneIsNotAFriend() {
        when(conversations.lockGroup(10L)).thenReturn(Optional.of(group(10L)));
        when(members.lockMember(10L, 1L)).thenReturn(Optional.of(member(10L, 1L, GroupMember.Role.ADMIN)));
        when(references.countActiveFriends(1L, List.of(2L, 3L))).thenReturn(1L);
        assertError(() -> service.addMembers(1L, 10L, List.of(2L, 3L)), "FORBIDDEN");
        verify(members, never()).save(any());
        verifyNoInteractions(events);
    }

    @Test
    void rejectsNonFriendBeforeCapacityCheck() {
        List<Long> requestedIds = LongStream.rangeClosed(2, 257).boxed().toList();
        when(conversations.lockGroup(10L)).thenReturn(Optional.of(group(10L)));
        when(members.lockMember(10L, 1L)).thenReturn(Optional.of(member(10L, 1L, GroupMember.Role.ADMIN)));
        when(references.countActiveFriends(1L, requestedIds)).thenReturn(255L);

        assertError(() -> service.addMembers(1L, 10L, requestedIds), "FORBIDDEN");

        verify(members, never()).lockExistingMembers(anyLong(), anyCollection());
        verify(members, never()).save(any());
        verify(conversations, never()).touchUpdatedAt(anyLong());
        verifyNoInteractions(events);
    }

    @Test
    void rejectsAddingSelfToGroup() {
        assertActorRejected(GroupMember.Role.OWNER, List.of(1L));
    }

    @Test
    void rejectsEntireBatchWhenItContainsActor() {
        assertActorRejected(GroupMember.Role.ADMIN, List.of(2L, 1L, 3L));
    }

    private void assertActorRejected(GroupMember.Role role, List<Long> requestedIds) {
        when(conversations.lockGroup(10L)).thenReturn(Optional.of(group(10L)));
        when(members.lockMember(10L, 1L)).thenReturn(Optional.of(member(10L, 1L, role)));

        assertThatThrownBy(() -> service.addMembers(1L, 10L, requestedIds))
                .isInstanceOfSatisfying(ApiException.class, error -> {
                    assertThat(error.getStatus()).isEqualTo(HttpStatus.FORBIDDEN);
                    assertThat(error.getCode()).isEqualTo("FORBIDDEN");
                });
        verify(members, never()).lockExistingMembers(anyLong(), anyCollection());
        verify(members, never()).save(any());
        verify(conversations, never()).touchUpdatedAt(anyLong());
        verifyNoInteractions(references, events);
    }

    @Test
    void adminCannotRemoveAdmin() {
        when(conversations.lockGroup(10L)).thenReturn(Optional.of(group(10L)));
        when(members.lockMember(10L, 1L)).thenReturn(Optional.of(member(10L, 1L, GroupMember.Role.ADMIN)));
        when(members.lockMember(10L, 2L)).thenReturn(Optional.of(member(10L, 2L, GroupMember.Role.ADMIN)));
        assertError(() -> service.removeMember(1L, 10L, 2L), "FORBIDDEN");
        verifyNoInteractions(events);
    }

    private void stubInvite(int hours) {
        var now = LocalDateTime.now(ZoneOffset.UTC);
        when(references.lockActiveUser(2L)).thenReturn(true);
        when(invites.findConversationIdByTokenHash(anyString())).thenReturn(Optional.of(10L));
        when(conversations.lockGroup(10L)).thenReturn(Optional.of(group(10L)));
        when(invites.lockByTokenHash(anyString())).thenReturn(Optional.of(
                new GroupInviteLink(10L, "hash", 1L, now.minusDays(1), now.plusHours(hours))));
    }

    private void stubDetail(GroupMember viewer) {
        when(conversations.lockForRead(10L)).thenReturn(Optional.of(group(10L)));
        when(members.findActiveMember(10L, viewer.getUserId())).thenReturn(Optional.of(viewer));
        var summary = mock(GroupDtos.SummaryView.class);
        when(summary.toDto()).thenAnswer(call -> new GroupDtos.Summary(10L, "Team", viewer.getRole(), 0, null));
        when(conversations.findMemberSummary(10L, viewer.getUserId())).thenReturn(Optional.of(summary));
    }

    private void assertError(Runnable action, String code) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(ApiException.class,
                error -> assertThat(error.getCode()).isEqualTo(code));
    }

    private GroupConversation group(long id) {
        var group = new GroupConversation("Team", 1L);
        ReflectionTestUtils.setField(group, "id", id);
        return group;
    }
    private GroupMember member(long groupId, long userId, GroupMember.Role role) { return new GroupMember(groupId, userId, role); }
}
