package com.example.chatapp.auth.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import com.example.chatapp.auth.dto.PasswordDto.ResetPasswordRequest;
import com.example.chatapp.auth.entity.AuthSession;
import com.example.chatapp.auth.entity.OtpChallenge;
import com.example.chatapp.auth.entity.OtpPurpose;
import com.example.chatapp.auth.repository.AuthSessionRepository;
import com.example.chatapp.auth.repository.OtpChallengeRepository;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.user.entity.User;
import com.example.chatapp.user.entity.UserStatus;
import com.example.chatapp.user.repository.UserRepository;

class PasswordServiceTest {
    private final UserRepository users = mock(UserRepository.class);
    private final AuthSessionRepository auth = mock(AuthSessionRepository.class);
    private final OtpChallengeRepository challenges = mock(OtpChallengeRepository.class);
    private final PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
    private final SessionService sessions = mock(SessionService.class);
    private final OtpService otp = mock(OtpService.class);
    private final PasswordService service = new PasswordService(users, challenges, auth, otp, sessions, tx, event -> {});
    private final CurrentUser owner = new CurrentUser(1L, UUID.randomUUID());
    private final LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
    private final String digest = "a".repeat(64);
    private final ResetPasswordRequest request = new ResetPasswordRequest("token", "NewPass123");

    PasswordServiceTest() {
        when(tx.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        when(otp.resetTokenHash("token")).thenReturn(digest);
    }

    @Test
    void limitsConcurrentFailuresAcrossSessionsOfOneUser() throws Exception {
        active(service.encode("CurrentPass9"));
        var start = new java.util.concurrent.CountDownLatch(1);
        var results = new java.util.ArrayList<java.util.concurrent.Future<String>>();
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(6)) {
            for (int i = 0; i < 6; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    var session = new CurrentUser(1L, UUID.randomUUID());
                    return assertThrows(ApiException.class,
                            () -> service.change(session, "wrong", "NewPass123")).getCode();
                }));
            }
            start.countDown();
            var codes = new java.util.ArrayList<String>();
            for (var result : results) {
                codes.add(result.get(30, java.util.concurrent.TimeUnit.SECONDS));
            }
            assertEquals(5, java.util.Collections.frequency(codes, "INVALID_CURRENT_PASSWORD"));
            assertEquals(1, java.util.Collections.frequency(codes, "RATE_LIMITED"));
        }
        var limit = assertThrows(AuthService.RateLimited.class,
                () -> service.change(owner, "CurrentPass9", "NewPass123"));
        assertTrue(limit.getRetryAfterSeconds() > 0 && limit.getRetryAfterSeconds() <= 900);
        verify(users, times(5)).findById(1L);
        var other = new CurrentUser(2L, UUID.randomUUID());
        assertEquals("UNAUTHORIZED", assertThrows(ApiException.class,
                () -> service.change(other, "wrong", "NewPass123")).getCode());
    }

    private User active(String hash) {
        var user = new User("+84901234567", "test@example.com", hash, "An");
        ReflectionTestUtils.setField(user, "status", UserStatus.ACTIVE);
        ReflectionTestUtils.setField(user, "id", 1L);
        when(users.findById(1L)).thenReturn(Optional.of(user));
        when(users.findWithLockById(1L)).thenReturn(Optional.of(user));
        return user;
    }

    private OtpChallenge prepareReset(int minutesAgo) {
        var start = now.minusMinutes(minutesAgo);
        var challenge = new OtpChallenge(1L, OtpPurpose.RESET_PASSWORD, "b".repeat(64),
                start, start.plusMinutes(5));
        challenge.consumeForPasswordReset(digest, start);
        var info = mock(OtpChallengeRepository.ResetTokenInfo.class);
        when(info.getUserId()).thenReturn(1L);
        when(info.getResetTokenExpiresAt()).thenReturn(challenge.getResetTokenExpiresAt());
        when(challenges.findByResetTokenHash(digest)).thenReturn(Optional.of(info));
        when(challenges.findWithLockByResetTokenHash(digest)).thenReturn(Optional.of(challenge));
        return challenge;
    }

    @Test
    void unicodeBeyond72BytesIsNotTruncated() {
        String prefix = "ệ".repeat(30);
        String hash = service.encode(prefix + "1a");
        assertTrue(hash.startsWith("$argon2id$"));
        assertTrue(service.matches(prefix + "1a", hash));
        assertFalse(service.matches(prefix + "1b", hash));
        assertNotEquals(hash, service.encode(prefix + "1a"));
    }

    @Test
    void weakPasswordStopsBeforeLookup() {
        var error = assertThrows(ApiException.class,
                () -> service.reset(new ResetPasswordRequest("token", "123")));
        assertEquals("WEAK_PASSWORD", error.getCode());
        verifyNoInteractions(challenges, sessions, tx);
    }

    @Test
    void invalidOrExpiredTokenDoesNotStartWriteTransaction() {
        assertEquals("OTP_INVALID", assertThrows(ApiException.class, () -> service.reset(request)).getCode());
        prepareReset(11);
        assertEquals("OTP_EXPIRED", assertThrows(ApiException.class, () -> service.reset(request)).getCode());
        verifyNoInteractions(tx, sessions);
    }

    @Test
    void resetConsumesTokenAndRevokesAll() {
        var user = active("previous");
        var challenge = prepareReset(1);
        service.reset(request);
        assertTrue(service.matches(request.newPassword(), user.getPasswordHash()));
        assertNotNull(challenge.getResetTokenUsedAt());
        verify(sessions).revokeAll(1L);
        verify(tx).commit(any());
    }

    @Test
    void tokenConsumedAfterFirstReadIsRejectedUnderLock() {
        var user = active("previous");
        prepareReset(1).markResetTokenUsed(now);
        assertEquals("OTP_INVALID", assertThrows(ApiException.class, () -> service.reset(request)).getCode());
        assertEquals("previous", user.getPasswordHash());
        verify(tx).rollback(any());
        verifyNoInteractions(sessions);
    }

    @Test
    void changeKeepsOnlyCurrentSession() {
        var user = active(service.encode("OldPass123"));
        var session = new AuthSession(1L, digest, now.minusMinutes(1), now.plusDays(1));
        when(auth.findWithLockById(owner.sessionId())).thenReturn(Optional.of(session));
        service.change(owner, "OldPass123", "NewPass123");
        assertTrue(service.matches("NewPass123", user.getPasswordHash()));
        verify(sessions).revokeOthers(owner);
        verify(sessions, never()).revokeAll(anyLong());
        verify(tx).commit(any());
    }

    @Test
    void wrongPasswordReturns400() {
        active(service.encode("OldPass123"));
        var error = assertThrows(ApiException.class, () -> service.change(owner, "wrong", "NewPass123"));
        assertEquals(400, error.getStatus().value());
        assertEquals("INVALID_CURRENT_PASSWORD", error.getCode());
        verifyNoInteractions(tx, sessions);
    }

    @Test
    void concurrentChangeDoesNotOverwriteNewerHash() {
        var user = active(service.encode("OldPass123"));
        when(users.findWithLockById(1L)).thenAnswer(call -> {
            user.replacePasswordHash("newer");
            return Optional.of(user);
        });
        assertThrows(ApiException.class, () -> service.change(owner, "OldPass123", "NewPass123"));
        assertEquals("newer", user.getPasswordHash());
        verify(tx).rollback(any());
        verifyNoInteractions(sessions);
    }

    @Test
    void failedRevocationRollsBackReset() {
        active("previous");
        prepareReset(1);
        doThrow(new IllegalStateException()).when(sessions).revokeAll(1L);
        assertThrows(IllegalStateException.class, () -> service.reset(request));
        verify(tx).rollback(any());
        verify(tx, never()).commit(any());
    }

    @Test
    void deactivateDisablesUserClearsProfileAndRevokesAllSessions() {
        var user = active(service.encode("OldPass123"));
        user.updateBio("About me");
        user.updateAvatar(10L);
        user.updateCover(20L);
        var session = new AuthSession(1L, digest, now.minusMinutes(1), now.plusDays(1));
        when(auth.findWithLockById(owner.sessionId())).thenReturn(Optional.of(session));
        service.deactivate(owner, "OldPass123");
        assertEquals(UserStatus.DISABLED, user.getStatus());
        assertNull(user.getBio());
        assertNull(user.getAvatarFileId());
        assertNull(user.getCoverFileId());
        verify(sessions).revokeAll(1L);
        verify(tx).commit(any());
    }

    @Test
    void deactivateRejectsWrongPasswordWithoutTransaction() {
        active(service.encode("OldPass123"));
        var error = assertThrows(ApiException.class, () -> service.deactivate(owner, "wrong"));
        assertEquals(400, error.getStatus().value());
        assertEquals("INVALID_CURRENT_PASSWORD", error.getCode());
        verifyNoInteractions(tx, sessions);
    }

    @Test
    void deactivateRejectsConcurrentPasswordChangeUnderLock() {
        var user = active(service.encode("OldPass123"));
        when(users.findWithLockById(1L)).thenAnswer(call -> {
            user.replacePasswordHash("newer");
            return Optional.of(user);
        });
        assertThrows(ApiException.class, () -> service.deactivate(owner, "OldPass123"));
        assertEquals(UserStatus.ACTIVE, user.getStatus());
        verify(tx).rollback(any());
        verifyNoInteractions(sessions);
    }
}
