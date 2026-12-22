package com.example.chatapp.user.entity;

import java.time.LocalDateTime;
import java.util.Objects;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

@Entity
@Table(name = "user_settings")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class UserSettings {

    private static final String DEFAULT_LANGUAGE = "vi";

    @Id
    @Column(
            name = "user_id",
            nullable = false,
            updatable = false
    )
    private Long userId;

    @Column(
            name = "app_language",
            nullable = false,
            length = 35
    )
    private String appLanguage;

    @Column(
            name = "translation_language",
            nullable = false,
            length = 35
    )
    private String translationLanguage;

    @Enumerated(EnumType.STRING)
    @Column(name = "theme", nullable = false)
    private Theme theme;

    @Column(
            name = "updated_at",
            nullable = false,
            insertable = false,
            updatable = false
    )
    private LocalDateTime updatedAt;

    public UserSettings(Long userId) {
        this.userId = Objects.requireNonNull(
                userId,
                "userId không được null"
        );
        this.appLanguage = DEFAULT_LANGUAGE;
        this.translationLanguage = DEFAULT_LANGUAGE;
        this.theme = Theme.SYSTEM;
    }
}