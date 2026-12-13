package com.example.chatapp.group.repository;

import com.example.chatapp.group.dto.GroupDtos.SummaryView;
import com.example.chatapp.group.entity.GroupConversation;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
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
public interface GroupConversationRepository extends JpaRepository<GroupConversation, Long> {
    String ACTIVE_GROUP = "g.type = GROUP and g.status = ACTIVE";

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from GroupConversation g where g.id = :id and " + ACTIVE_GROUP)
    Optional<GroupConversation> lockActiveGroup(long id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from GroupConversation g where g.id = :id and g.type = GROUP")
    Optional<GroupConversation> lockGroupForJoin(long id);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select g from GroupConversation g where g.id = :id and " + ACTIVE_GROUP)
    Optional<GroupConversation> lockForRead(long id);

    @Query("""
        select g.id as id, g.title as title, m.role as role, m.unreadCount as unreadCount, g.updatedAt as updatedAt
        from GroupConversation g join GroupMember m on m.id.conversationId = g.id
        where g.type = GROUP and g.status = ACTIVE and m.id.userId = :userId and m.leftAt is null
          and (:cursorAt is null or g.updatedAt < :cursorAt or (g.updatedAt = :cursorAt and g.id < :cursorId))
        order by g.updatedAt desc, g.id desc
        """)
    List<SummaryView> findGroupPage(long userId, LocalDateTime cursorAt, long cursorId, Pageable pageable);

    @Query("""
        select g.id as id, g.title as title, m.role as role, m.unreadCount as unreadCount, g.updatedAt as updatedAt
        from GroupConversation g join GroupMember m on m.id.conversationId = g.id
        where g.id = :groupId and g.type = GROUP and g.status = ACTIVE
          and m.id.userId = :userId and m.leftAt is null
        """)
    Optional<SummaryView> findMemberSummary(long groupId, long userId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
        update conversations set updated_at = CURRENT_TIMESTAMP(3)
        where id = :id and type = 'GROUP' and status = 'ACTIVE'
        """, nativeQuery = true)
    void touchUpdatedAt(long id);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update GroupConversation g set g.status = CLOSED where g.id = :id and " + ACTIVE_GROUP)
    void closeGroup(long id);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("""
        update GroupConversation g set g.lastMessageId = :messageId
        where g.id = :id and g.type = GROUP and g.status = ACTIVE
          and (g.lastMessageId is null or g.lastMessageId < :messageId)
        """)
    void setLastMessage(long id, long messageId);
}
