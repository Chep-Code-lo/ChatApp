package com.example.chatapp.auth.repository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.example.chatapp.auth.entity.AuthSession;

import jakarta.persistence.LockModeType;

@Repository
public interface AuthSessionRepository
        extends JpaRepository<AuthSession, UUID> {

    Optional<AuthSession> findByRefreshTokenHash(
            String refreshTokenHash
    );

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    Optional<AuthSession> findWithLockById(UUID id);

    boolean existsByIdAndUserIdAndRevokedAtIsNullAndExpiresAtAfter(
            UUID id,
            Long userId,
            LocalDateTime now
    );

    List<AuthSession> findAllByPrevRefreshTokenHashAndRevokedAtIsNull(
            String prevRefreshTokenHash
    );

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query("""
            UPDATE AuthSession s
            SET s.prevRefreshTokenHash = :currentHash,
                s.refreshTokenHash = :newHash,
                s.lastUsedAt = :now
            WHERE s.id = :sessionId
              AND s.refreshTokenHash = :currentHash
              AND s.revokedAt IS NULL
              AND s.expiresAt > :now
            """)
    int rotateRefreshToken(
            @Param("sessionId") UUID sessionId,
            @Param("currentHash") String currentHash,
            @Param("newHash") String newHash,
            @Param("now") LocalDateTime now
    );

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query("""
            UPDATE AuthSession s
            SET s.revokedAt = :now
            WHERE s.id = :sessionId
              AND s.userId = :userId
              AND s.revokedAt IS NULL
            """)
    int revokeSession(
            @Param("sessionId") UUID sessionId,
            @Param("userId") Long userId,
            @Param("now") LocalDateTime now
    );

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query("""
            UPDATE AuthSession s
            SET s.revokedAt = :now
            WHERE s.userId = :userId
              AND s.revokedAt IS NULL
            """)
    int revokeAllSessions(
            @Param("userId") Long userId,
            @Param("now") LocalDateTime now
    );

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query("""
            UPDATE AuthSession s
            SET s.revokedAt = :now
            WHERE s.userId = :userId
              AND s.id <> :currentSessionId
              AND s.revokedAt IS NULL
            """)
    int revokeOtherSessions(
            @Param("userId") Long userId,
            @Param("currentSessionId") UUID currentSessionId,
            @Param("now") LocalDateTime now
    );
}
