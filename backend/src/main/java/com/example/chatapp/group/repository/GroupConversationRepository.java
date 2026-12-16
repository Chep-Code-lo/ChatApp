package com.example.chatapp.group.repository;

import com.example.chatapp.group.dto.GroupDtos.SummaryView;
import com.example.chatapp.group.entity.GroupConversation;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Transactional(propagation = Propagation.MANDATORY)
public interface GroupConversationRepository extends JpaRepository<GroupConversation, Long> {
    String ACTIVE_GROUP = "g.type = com.example.chatapp.group.entity.GroupConversation$Type.GROUP and g.status = ACTIVE";

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select g from GroupConversation g where g.id = :id and g.type = com.example.chatapp.group.entity.GroupConversation$Type.GROUP")
    Optional<GroupConversation> lockGroup(long id);

    @Lock(LockModeType.PESSIMISTIC_READ)
    @Query("select g from GroupConversation g where g.id = :id and " + ACTIVE_GROUP)
    Optional<GroupConversation> lockForRead(long id);

    @Query("""
        select g.id as id, g.title as title, m.role as role, m.unreadCount as unreadCount, g.updatedAt as updatedAt
        from GroupConversation g join GroupMember m on m.id.conversationId = g.id
        where g.id = :groupId and g.type = com.example.chatapp.group.entity.GroupConversation$Type.GROUP and g.status = ACTIVE
          and m.id.userId = :userId and m.leftAt is null
        """)
    Optional<SummaryView> findMemberSummary(long groupId, long userId);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
        update conversations set updated_at = UTC_TIMESTAMP(3)
        where id = :id and type = 'GROUP' and status = 'ACTIVE'
        """, nativeQuery = true)
    void touchUpdatedAt(long id);
}
