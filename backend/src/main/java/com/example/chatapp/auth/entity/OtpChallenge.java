package com.example.chatapp.auth.entity;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "otp_challenges")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class OtpChallenge {

    private static final int FAILED_ATTEMPT_LIMIT = 5;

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

    @Enumerated(EnumType.STRING)
    @Column(
            name = "purpose",
            nullable = false,
            updatable = false
    )
    private OtpPurpose purpose;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(
            name = "code_hash",
            nullable = false,
            length = 64
    )
    private String codeHash;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private OtpStatus status;

    @Column(
            name = "attempts",
            nullable = false,
            columnDefinition = "TINYINT UNSIGNED"
    )
    private short attempts;

    @Column(
            name = "send_count",
            nullable = false,
            columnDefinition = "SMALLINT UNSIGNED"
    )
    private int sendCount;

    @Column(name = "last_sent_at", nullable = false)
    private LocalDateTime lastSentAt;

    @Column(name = "expires_at", nullable = false)
    private LocalDateTime expiresAt;

    @Column(name = "consumed_at")
    private LocalDateTime consumedAt;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "reset_token_hash", length = 64)
    private String resetTokenHash;

    @Column(name = "reset_token_expires_at")
    private LocalDateTime resetTokenExpiresAt;

    @Column(name = "reset_token_used_at")
    private LocalDateTime resetTokenUsedAt;

    @Column(
            name = "created_at",
            nullable = false,
            insertable = false,
            updatable = false
    )
    private LocalDateTime createdAt;

    public OtpChallenge(
            Long userId,
            OtpPurpose purpose,
            String codeHash,
            LocalDateTime lastSentAt,
            LocalDateTime expiresAt
    ) {
        this.userId = Objects.requireNonNull(
                userId,
                "userId không được null"
        );
        this.purpose = Objects.requireNonNull(
                purpose,
                "purpose không được null"
        );
        this.codeHash = Objects.requireNonNull(
                codeHash,
                "codeHash không được null"
        );
        this.lastSentAt = Objects.requireNonNull(
                lastSentAt,
                "lastSentAt không được null"
        );
        this.expiresAt = Objects.requireNonNull(
                expiresAt,
                "expiresAt không được null"
        );

        if (codeHash.length() != 64) {
            throw new IllegalArgumentException(
                    "codeHash phải có đúng 64 ký tự"
            );
        }

        if (!expiresAt.isAfter(lastSentAt)) {
            throw new IllegalArgumentException(
                    "expiresAt phải sau lastSentAt"
            );
        }

        this.status = OtpStatus.ACTIVE;
        this.attempts = 0;
        this.sendCount = 1;
    }

    public boolean isExpired(LocalDateTime now) {
        return !now.isBefore(expiresAt);
    }

    public void recordFailedAttempt(LocalDateTime now) {
        requireUsableCode(now);
        if (++attempts > FAILED_ATTEMPT_LIMIT) {
            status = OtpStatus.LOCKED;
        }
    }

    public void resend(String newCodeHash, LocalDateTime now) {
        if (status != OtpStatus.ACTIVE || now.isBefore(lastSentAt.plusSeconds(60))
                || sendCount >= 65535) {
            throw new IllegalStateException("Không thể gửi lại OTP.");
        }
        if (newCodeHash == null || newCodeHash.length() != 64 || codeHash.equals(newCodeHash)) {
            throw new IllegalArgumentException("Giá trị băm OTP mới không hợp lệ.");
        }
        codeHash = newCodeHash;
        lastSentAt = now;
        expiresAt = now.plusMinutes(5);
        sendCount++;
    }

    public void consumeRegistration(LocalDateTime now) {
        if (purpose != OtpPurpose.REGISTER) {
            throw new IllegalStateException("OTP không dùng để đăng ký.");
        }
        consume(now);
    }

    public void consumeForPasswordReset(String tokenHash, LocalDateTime now) {
        if (purpose != OtpPurpose.RESET_PASSWORD) {
            throw new IllegalStateException("OTP không dùng để đặt lại mật khẩu.");
        }
        if (tokenHash == null || tokenHash.length() != 64) {
            throw new IllegalArgumentException("Giá trị băm reset token không hợp lệ.");
        }
        consume(now);
        resetTokenHash = tokenHash;
        resetTokenExpiresAt = now.plusMinutes(10);
    }

    public void markResetTokenUsed(LocalDateTime now) {
        if (purpose != OtpPurpose.RESET_PASSWORD || status != OtpStatus.CONSUMED
                || resetTokenHash == null || resetTokenUsedAt != null
                || resetTokenExpiresAt == null || now.isBefore(consumedAt)
                || !now.isBefore(resetTokenExpiresAt)) {
            throw new IllegalStateException("Reset token không còn hiệu lực.");
        }
        resetTokenUsedAt = now;
    }

    private void consume(LocalDateTime now) {
        requireUsableCode(now);
        status = OtpStatus.CONSUMED;
        consumedAt = now;
    }

    private void requireUsableCode(LocalDateTime now) {
        if (status != OtpStatus.ACTIVE || now.isBefore(lastSentAt) || isExpired(now)) {
            throw new IllegalStateException("OTP không còn hiệu lực.");
        }
    }
}
