package com.example.chatapp.auth.entity;

import java.time.LocalDateTime;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "user_totp")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserTotp {

    @Id
    @Column(name = "user_id", nullable = false, updatable = false)
    private Long userId;

    @Column(name = "secret_encrypted", nullable = false, length = 255)
    private String secretEncrypted;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Column(name = "last_used_step")
    private Long lastUsedStep;

    @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false, insertable = false, updatable = false)
    private LocalDateTime updatedAt;

    public UserTotp(Long userId, String secretEncrypted) {
        this.userId = userId;
        this.secretEncrypted = secretEncrypted;
        this.enabled = false;
    }

    public void replacePendingSecret(String encrypted) {
        this.secretEncrypted = encrypted;
        this.enabled = false;
        this.lastUsedStep = null;
    }

    public void enable(long step) {
        this.enabled = true;
        this.lastUsedStep = step;
    }

    public void markUsed(long step) {
        this.lastUsedStep = step;
    }
}
