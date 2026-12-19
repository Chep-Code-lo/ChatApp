package com.example.chatapp.auth.entity;

import java.time.LocalDateTime;
import java.util.Objects;
import java.util.UUID;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "user_devices")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserDevice {

    private static final int MAX_PLATFORM_LENGTH = 20;
    private static final int MAX_FCM_TOKEN_LENGTH = 512;

    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(
            name = "device_id",
            nullable = false,
            updatable = false,
            length = 36
    )
    private UUID deviceId;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(
            name = "session_id",
            nullable = false,
            length = 36
    )
    private UUID sessionId;

    @Column(
            name = "platform",
            nullable = false,
            length = MAX_PLATFORM_LENGTH
    )
    private String platform;

    @Column(
            name = "fcm_token",
            nullable = false,
            length = MAX_FCM_TOKEN_LENGTH
    )
    private String fcmToken;

    @Column(
            name = "updated_at",
            nullable = false,
            insertable = false,
            updatable = false
    )
    private LocalDateTime updatedAt;

    public UserDevice(
            UUID deviceId,
            Long userId,
            UUID sessionId,
            String platform,
            String fcmToken
    ) {
        this.deviceId = Objects.requireNonNull(
                deviceId,
                "deviceId không được null"
        );

        updateRegistration(
                userId,
                sessionId,
                platform,
                fcmToken
        );
    }

    public void updateRegistration(
            Long userId,
            UUID sessionId,
            String platform,
            String fcmToken
    ) {
        Objects.requireNonNull(userId, "userId không được null");
        Objects.requireNonNull(sessionId, "sessionId không được null");
        Objects.requireNonNull(platform, "platform không được null");
        Objects.requireNonNull(fcmToken, "fcmToken không được null");

        if (userId <= 0) {
            throw new IllegalArgumentException(
                    "userId phải lớn hơn 0"
            );
        }

        if (platform.isBlank() || platform.length() > MAX_PLATFORM_LENGTH) {
            throw new IllegalArgumentException(
                    "platform phải có từ 1 đến 20 ký tự"
            );
        }

        if (fcmToken.isBlank() || fcmToken.length() > MAX_FCM_TOKEN_LENGTH) {
            throw new IllegalArgumentException(
                    "fcmToken phải có từ 1 đến 512 ký tự"
            );
        }

        this.userId = userId;
        this.sessionId = sessionId;
        this.platform = platform;
        this.fcmToken = fcmToken;
    }
}