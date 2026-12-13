package com.example.chatapp.group.repository;

import com.example.chatapp.group.dto.GroupDtos.MemberView;
import com.example.chatapp.group.entity.GroupMember;
import com.example.chatapp.group.entity.GroupMemberId;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Transactional(propagation = Propagation.MANDATORY)
public interface GroupMemberRepository extends JpaRepository<GroupMember, GroupMemberId> {
    String ACTIVE_GROUP = """
        exists (select g.id from GroupConversation g
                where g.id = m.id.conversationId and g.type = GROUP and g.status = ACTIVE)
        """;
    String ACTIVE_MEMBER_PROJECTION = """
        select m.user_id as userId, u.display_name as displayName, u.avatar_file_id as avatarFileId,
               m.role as role, m.joined_at as joinedAt
        from conversation_members m
        join conversations g on g.id = m.conversation_id
        join users u on u.id = m.user_id
        where m.conversation_id = :groupId and m.left_at is null
          and g.type = 'GROUP' and g.status = 'ACTIVE'
        """;

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select m from GroupMember m where m.id.conversationId = :groupId and m.id.userId = :userId and "
            + ACTIVE_GROUP)
    Optional<GroupMember> lockMember(long groupId, long userId);

    @Query("""
        select m from GroupMember m
        where m.id.conversationId = :groupId and m.id.userId = :userId and m.leftAt is null
          and
        """ + ACTIVE_GROUP)
    Optional<GroupMember> findActiveMember(long groupId, long userId);

    @Query("select count(m) from GroupMember m where m.id.conversationId = :groupId and m.leftAt is null and "
            + ACTIVE_GROUP)
    long countActiveMembers(long groupId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("""
        select m from GroupMember m
        where m.id.conversationId = :groupId and m.id.userId in :userIds
          and
        """ + ACTIVE_GROUP + " order by m.id.userId")
    List<GroupMember> lockExistingMembers(long groupId, Collection<Long> userIds);

    @Query(value = ACTIVE_MEMBER_PROJECTION + """
        order by field(m.role, 'OWNER', 'ADMIN', 'MEMBER'), m.joined_at, m.user_id
        """, nativeQuery = true)
    List<MemberView> findActiveMembers(long groupId, Pageable pageable);

    @Query(value = ACTIVE_MEMBER_PROJECTION + """
        and m.user_id > :afterId
        order by m.user_id
        """, nativeQuery = true)
    List<MemberView> findMemberPage(long groupId, long afterId, Pageable pageable);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        update GroupMember m set m.unreadCount = m.unreadCount + 1
        where m.id.conversationId = :groupId and m.leftAt is null and m.id.userId <> :senderId
          and
        """ + ACTIVE_GROUP)
    void incrementUnread(long groupId, long senderId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        update GroupMember m set m.lastReadMessageId = :messageId, m.unreadCount = :unread
        where m.id.conversationId = :groupId and m.id.userId = :userId and m.leftAt is null
          and (m.lastReadMessageId is null or m.lastReadMessageId < :messageId)
          and
        """ + ACTIVE_GROUP)
    void advanceReadCursor(long groupId, long userId, long messageId, int unread);
}
