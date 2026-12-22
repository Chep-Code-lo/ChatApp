package com.example.chatapp.auth.repository;

import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import com.example.chatapp.auth.entity.UserDevice;

@Repository
public interface UserDeviceRepository
        extends JpaRepository<UserDevice, UUID> {

    // Match exact bytes so a late FCM response cannot remove a rotated token.
    @Modifying
    @Transactional
    @Query(value = "DELETE FROM user_devices WHERE CAST(fcm_token AS BINARY) = CAST(:token AS BINARY)", nativeQuery = true)
    int deleteUnregisteredToken(@Param("token") String token);

    // A row lock alone cannot serialize two first registrations of the same device.
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            INSERT INTO user_devices (device_id, user_id, session_id, platform, fcm_token)
            VALUES (:deviceId, :userId, :sessionId, :platform, :token)
            ON DUPLICATE KEY UPDATE
                user_id = :userId, session_id = :sessionId,
                platform = :platform, fcm_token = :token
            """, nativeQuery = true)
    void upsertRegistration(@Param("deviceId") String deviceId,
                            @Param("userId") Long userId,
                            @Param("sessionId") String sessionId,
                            @Param("platform") String platform,
                            @Param("token") String token);

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query("""
            DELETE FROM UserDevice d
            WHERE d.deviceId = :deviceId
              AND d.userId = :userId
              AND d.sessionId = :sessionId
            """)
    int deleteRegistration(
            @Param("deviceId") UUID deviceId,
            @Param("userId") Long userId,
            @Param("sessionId") UUID sessionId
    );

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query("""
            DELETE FROM UserDevice d
            WHERE d.sessionId = :sessionId
              AND d.userId = :userId
            """)
    int deleteBySession(
            @Param("sessionId") UUID sessionId,
            @Param("userId") Long userId
    );

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query("""
            DELETE FROM UserDevice d
            WHERE d.userId = :userId
            """)
    int deleteAllByUser(
            @Param("userId") Long userId
    );

    @Modifying(
            flushAutomatically = true,
            clearAutomatically = true
    )
    @Query("""
            DELETE FROM UserDevice d
            WHERE d.userId = :userId
              AND d.sessionId <> :currentSessionId
            """)
    int deleteOtherSessionsByUser(
            @Param("userId") Long userId,
            @Param("currentSessionId") UUID currentSessionId
    );
}
