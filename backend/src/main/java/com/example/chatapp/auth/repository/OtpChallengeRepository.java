package com.example.chatapp.auth.repository;

import java.time.LocalDateTime;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.example.chatapp.auth.entity.OtpChallenge;
import com.example.chatapp.auth.entity.OtpPurpose;

import jakarta.persistence.LockModeType;

@Repository
public interface OtpChallengeRepository
        extends JpaRepository<OtpChallenge, UUID> {

    interface ResetTokenInfo {
        Long getUserId();
        LocalDateTime getResetTokenExpiresAt();
        LocalDateTime getResetTokenUsedAt();
    }

    Optional<ResetTokenInfo> findByResetTokenHash(String resetTokenHash);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<OtpChallenge> findWithLockById(UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<OtpChallenge> findWithLockByResetTokenHash(
            String resetTokenHash
    );

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query("""
            UPDATE OtpChallenge o
            SET o.status =
                com.example.chatapp.auth.entity.OtpStatus.INVALIDATED
            WHERE o.userId = :userId
              AND o.purpose = :purpose
              AND o.status =
                com.example.chatapp.auth.entity.OtpStatus.ACTIVE
            """)
    int invalidateActiveChallenges(
            @Param("userId") Long userId,
            @Param("purpose") OtpPurpose purpose
    );
}
