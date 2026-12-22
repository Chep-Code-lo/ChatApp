package com.example.chatapp.auth.entity;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "auth_sessions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AuthSession {

    private static final int TOKEN_HASH_LENGTH = 64;
    private static final int MAX_SESSION_DAYS = 30;

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(
            name = "id",
            nullable = false,
            updatable = false,
            length = 36
    )
    private UUID id;

    @Column(
            name = "user_id",
            nullable = false,
            updatable = false
    )
    private Long userId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(
            name = "refresh_token_hash",
            nullable = false,
            length = 64
    )
    private String refreshTokenHash;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(
            name = "prev_refresh_token_hash",
            length = 64
    )
    private String prevRefreshTokenHash;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "device_id", length = 36)
    private UUID deviceId;

    @Column(
            name = "created_at",
            nullable = false,
            updatable = false
    )
    private LocalDateTime createdAt;

    @Column(name = "last_used_at")
    private LocalDateTime lastUsedAt;

    @Column(
            name = "expires_at",
            nullable = false,
            updatable = false
    )
    private LocalDateTime expiresAt;

    @Column(name = "revoked_at")
    private LocalDateTime revokedAt;

    public AuthSession(
            Long userId,
            String refreshTokenHash,
            LocalDateTime createdAt,
            LocalDateTime expiresAt
    ) {
        this.userId = Objects.requireNonNull(
                userId,
                "userId không được null"
        );

        this.refreshTokenHash = Objects.requireNonNull(
                refreshTokenHash,
                "refreshTokenHash không được null"
        );

        this.createdAt = Objects.requireNonNull(
                createdAt,
                "createdAt không được null"
        );

        this.expiresAt = Objects.requireNonNull(
                expiresAt,
                "expiresAt không được null"
        );

        if (userId <= 0) {
            throw new IllegalArgumentException(
                    "userId phải lớn hơn 0"
            );
        }

        if (refreshTokenHash.length() != TOKEN_HASH_LENGTH) {
            throw new IllegalArgumentException(
                    "refreshTokenHash phải có đúng 64 ký tự"
            );
        }

        if (!expiresAt.isAfter(createdAt)) {
            throw new IllegalArgumentException(
                    "expiresAt phải sau createdAt"
            );
        }

        if (expiresAt.isAfter(createdAt.plusDays(MAX_SESSION_DAYS))) {
            throw new IllegalArgumentException(
                    "Thời hạn phiên không được vượt quá 30 ngày"
            );
        }
    }

    public boolean isActive(LocalDateTime now) {
        Objects.requireNonNull(now, "now không được null");

        return revokedAt == null && expiresAt.isAfter(now);
    }

    public void rotate(String nextHash, LocalDateTime now) {
        if (!isActive(now) || nextHash == null || nextHash.length() != TOKEN_HASH_LENGTH
                || nextHash.equals(refreshTokenHash)) {
            throw new IllegalStateException("Không thể xoay refresh token.");
        }
        prevRefreshTokenHash = refreshTokenHash;
        refreshTokenHash = nextHash;
        lastUsedAt = now;
    }

    public void initializeRefreshHash(String hash) {
        if (id == null || lastUsedAt != null || revokedAt != null || hash == null
                || hash.length() != TOKEN_HASH_LENGTH) {
            throw new IllegalStateException("Không thể khởi tạo refresh token.");
        }
        refreshTokenHash = hash;
        lastUsedAt = createdAt;
    }
}
