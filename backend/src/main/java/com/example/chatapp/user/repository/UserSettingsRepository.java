package com.example.chatapp.user.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import com.example.chatapp.user.entity.Theme;
import com.example.chatapp.user.entity.UserSettings;

@Repository
public interface UserSettingsRepository
        extends JpaRepository<UserSettings, Long> {

    @Modifying
    @Query(
            value = """
                    INSERT INTO user_settings (user_id)
                    VALUES (:userId)
                    """,
            nativeQuery = true
    )
    int insertDefaults(
            @Param("userId") Long userId
    );

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query("""
            UPDATE UserSettings s
            SET s.appLanguage =
                    COALESCE(:appLanguage, s.appLanguage),
                s.translationLanguage =
                    COALESCE(:translationLanguage, s.translationLanguage),
                s.theme =
                    COALESCE(:theme, s.theme)
            WHERE s.userId = :userId
            """)
    int updateSettings(
            @Param("userId") Long userId,
            @Param("appLanguage") String appLanguage,
            @Param("translationLanguage") String translationLanguage,
            @Param("theme") Theme theme
    );
}