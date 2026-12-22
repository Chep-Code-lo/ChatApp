package com.example.chatapp.user.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.example.chatapp.user.entity.User;
import com.example.chatapp.user.entity.UserStatus;

import jakarta.persistence.LockModeType;

@Repository
public interface UserRepository extends JpaRepository<User, Long> {

    // Creation, transfer and deactivation all lock the account before the group.
    @Query(value = """
            SELECT c.title FROM conversation_members m JOIN conversations c ON c.id=m.conversation_id
            WHERE m.user_id=:userId AND m.role='OWNER' AND m.left_at IS NULL
              AND c.type='GROUP' AND c.status='ACTIVE' ORDER BY c.id FOR UPDATE
            """, nativeQuery = true)
    List<String> lockOwnedGroupNames(long userId);

    interface PublicProfileView {
        Long getId();
        String getDisplayName();
        String getBio();
        Long getAvatarFileId();
        Long getCoverFileId();
    }

    interface Relationship {
        int getFriendCount();
        int getBlockedByMe();
        int getBlockCount();
    }

    @Query(value = """
            SELECT (SELECT COUNT(*) FROM friendships
                WHERE user_low=LEAST(:me,:peer) AND user_high=GREATEST(:me,:peer)) AS friendCount,
                COUNT(CASE WHEN blocker_id=:me THEN 1 END) AS blockedByMe, COUNT(*) AS blockCount
            FROM user_blocks WHERE (blocker_id=:me AND blocked_id=:peer)
                OR (blocker_id=:peer AND blocked_id=:me)
            """, nativeQuery = true)
    Relationship relationship(long me, long peer);

    @Modifying
    @Query(value = """
            INSERT INTO user_blocks (blocker_id,blocked_id) VALUES (:me,:peer)
            ON DUPLICATE KEY UPDATE blocker_id=:me
            """, nativeQuery = true)
    void block(long me, long peer);

    @Modifying
    @Query(value = "DELETE FROM user_blocks WHERE blocker_id=:me AND blocked_id=:peer", nativeQuery = true)
    void unblock(long me, long peer);

    interface MyProfileView extends PublicProfileView {
        String getPhoneNumber();
        String getEmail();
    }

    Optional<MyProfileView> findMyProfileByIdAndStatus(Long id, UserStatus status);

    Optional<PublicProfileView> findPublicProfileByIdAndStatus(Long id, UserStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<User> findWithLockById(Long id);

    Optional<User> findByPhoneNumber(String phoneNumber);

    Optional<User> findByPhoneNumberAndStatus(
            String phoneNumber,
            UserStatus status
    );

    List<User> findByPhoneNumberOrEmail(
            String phoneNumber,
            String email
    );

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query("""
            UPDATE User u
            SET u.status = com.example.chatapp.user.entity.UserStatus.ACTIVE
            WHERE u.id = :userId
              AND u.status = com.example.chatapp.user.entity.UserStatus.PENDING
              AND u.createdAt > :expirationCutoff
            """)
    int activatePendingUser(
            @Param("userId") Long userId,
            @Param("expirationCutoff") LocalDateTime expirationCutoff
    );

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query("""
            DELETE FROM User u
            WHERE u.id = :userId
              AND u.status = com.example.chatapp.user.entity.UserStatus.PENDING
              AND u.createdAt <= :expirationCutoff
            """)
    int deleteExpiredPendingUser(
            @Param("userId") Long userId,
            @Param("expirationCutoff") LocalDateTime expirationCutoff
    );

    // MySQL generates users.created_at using CURRENT_TIMESTAMP(3).
    // Use the same clock and limit the number of rows locked per transaction.
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            DELETE FROM users
            WHERE status = 'PENDING'
              AND created_at <= CURRENT_TIMESTAMP(3) - INTERVAL 24 HOUR
            ORDER BY created_at, id
            LIMIT :batchSize
            """, nativeQuery = true)
    int deleteExpiredPendingBatch(@Param("batchSize") int batchSize);
}
