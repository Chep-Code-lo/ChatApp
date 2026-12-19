package com.example.chatapp.group.repository;

import com.example.chatapp.group.entity.GroupInviteLink;
import jakarta.persistence.LockModeType;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface GroupInviteRepository extends JpaRepository<GroupInviteLink, Long> {
    @Query("select i.conversationId from GroupInviteLink i where i.tokenHash = :hash")
    Optional<Long> findConversationIdByTokenHash(String hash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from GroupInviteLink i where i.tokenHash = :hash")
    Optional<GroupInviteLink> lockByTokenHash(String hash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select i from GroupInviteLink i where i.id = :inviteId and i.conversationId = :groupId")
    Optional<GroupInviteLink> lockInvite(long groupId, long inviteId);

    @Query("select i from GroupInviteLink i where i.conversationId = :groupId and i.revokedAt is null and i.expiresAt > :now order by i.id")
    List<GroupInviteLink> findActiveForGroup(long groupId, LocalDateTime now);

    @Modifying
    @Query("update GroupInviteLink i set i.revokedAt = :now where i.conversationId = :groupId and i.revokedAt is null")
    void revokeAllForGroup(long groupId, LocalDateTime now);

    @Modifying
    @Query("update GroupInviteLink i set i.revokedAt = :now where i.conversationId = :groupId and i.createdBy = :userId and i.revokedAt is null")
    void revokeCreatedBy(long groupId, long userId, LocalDateTime now);
}
