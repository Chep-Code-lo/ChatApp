package com.example.chatapp.auth.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.aop.framework.ProxyFactory;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;
import org.springframework.transaction.interceptor.TransactionInterceptor;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.test.util.ReflectionTestUtils;
import com.example.chatapp.user.entity.User;
import com.example.chatapp.user.entity.UserStatus;

import com.example.chatapp.auth.dto.OtpDto.VerifyOtpRequest;
import com.example.chatapp.auth.entity.OtpChallenge;
import com.example.chatapp.auth.entity.OtpPurpose;
import com.example.chatapp.auth.entity.OtpStatus;
import com.example.chatapp.auth.repository.OtpChallengeRepository;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.user.repository.UserRepository;
import com.example.chatapp.user.repository.UserSettingsRepository;

class OtpServiceTest {
    private final OtpChallengeRepository challenges = mock(OtpChallengeRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final UserSettingsRepository settings = mock(UserSettingsRepository.class);
    private final PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
    private final UUID id = UUID.randomUUID();
    private final OtpService.MailQueue mail = mock(OtpService.MailQueue.class);
    private final OtpService service = new OtpService(challenges, users, settings,
            Base64.getEncoder().encodeToString(new byte[32]), Optional.of(mail));

    private OtpService transactional() {
        when(tx.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        var advice = new TransactionInterceptor();
        advice.setTransactionManager(tx);
        advice.setTransactionAttributeSource(new AnnotationTransactionAttributeSource());
        var factory = new ProxyFactory(service);
        factory.addAdvice(advice);
        return (OtpService) factory.getProxy();
    }

    private OtpChallenge prepare(OtpPurpose purpose, int minutesAgo) {
        var sent = LocalDateTime.now(ZoneOffset.UTC).minusMinutes(minutesAgo);
        var otp = new OtpChallenge(1L, purpose, service.codeHash(1L, purpose, "012345"),
                sent, sent.plusMinutes(5));
        when(challenges.findWithLockById(id)).thenReturn(Optional.of(otp));
        return otp;
    }

    private VerifyOtpRequest request(String code) {
        return new VerifyOtpRequest(id.toString(), code);
    }

    @Test
    void wrongGuessesCommitAndLock() {
        var otp = prepare(OtpPurpose.REGISTER, 1);
        var proxy = transactional();
        for (int i = 1; i <= 6; i++) {
            var error = assertThrows(ApiException.class, () -> proxy.verify(request("123456")));
            assertEquals(i > 5 ? "OTP_ATTEMPTS_EXCEEDED" : "OTP_INVALID", error.getCode());
        }
        assertEquals(OtpStatus.LOCKED, otp.getStatus());
        assertEquals(6, otp.getAttempts());
        verify(tx, times(6)).commit(any());
        assertEquals("OTP_ATTEMPTS_EXCEEDED",
                assertThrows(ApiException.class, () -> proxy.verify(request("012345"))).getCode());
        verifyNoInteractions(users, settings);
    }

    @Test
    void activationFailureRollsBack() {
        prepare(OtpPurpose.REGISTER, 1);
        var proxy = transactional();
        assertEquals("OTP_EXPIRED",
                assertThrows(ApiException.class, () -> proxy.verify(request("012345"))).getCode());
        verify(tx).rollback(any());
        verifyNoInteractions(settings);
    }

    @Test
    void registrationActivatesOnceWithoutToken() {
        var otp = prepare(OtpPurpose.REGISTER, 1);
        when(users.activatePendingUser(eq(1L), any())).thenReturn(1);
        assertTrue(service.verify(request("012345")).isEmpty());
        assertEquals(OtpStatus.CONSUMED, otp.getStatus());
        assertThrows(ApiException.class, () -> service.verify(request("012345")));
        verify(settings).insertDefaults(1L);
    }

    @Test
    void resetStoresOnlyHash() {
        var otp = prepare(OtpPurpose.RESET_PASSWORD, 1);
        String token = service.verify(request("012345")).orElseThrow().resetToken();
        assertEquals(43, token.length());
        assertEquals(service.resetTokenHash(token), otp.getResetTokenHash());
        assertNotEquals(token, otp.getResetTokenHash());
        assertThrows(ApiException.class, () -> service.verify(request("012345")));
        verifyNoInteractions(users, settings);
    }

    @Test
    void expiredAndMissingChallengesAreRejected() {
        assertEquals("OTP_INVALID",
                assertThrows(ApiException.class, () -> service.verify(request("012345"))).getCode());
        var otp = prepare(OtpPurpose.REGISTER, 6);
        assertEquals("OTP_EXPIRED",
                assertThrows(ApiException.class, () -> service.verify(request("012345"))).getCode());
        assertEquals(0, otp.getAttempts());
    }

    @Test
    void missingSecretFailsBeforeDatabaseAccess() {
        var unavailable = new OtpService(challenges, users, settings, "", Optional.empty());
        assertEquals(503, assertThrows(ApiException.class,
                () -> unavailable.verify(request("012345"))).getStatus().value());
        verifyNoInteractions(challenges);
    }

    @Test
    void generatedCodeIsSixDigitsAndHashIsScoped() {
        String code = service.generateCode();
        assertTrue(code.matches("[0-9]{6}"));
        String hash = service.codeHash(1L, OtpPurpose.REGISTER, code);
        assertNotEquals(hash, service.codeHash(2L, OtpPurpose.REGISTER, code));
        assertNotEquals(hash, service.codeHash(1L, OtpPurpose.RESET_PASSWORD, code));
    }

    @Test
    void retryAfterRoundsUpAndHonorsLongestWindow() {
        var limits = new OtpService.SendLimits();
        var start = LocalDateTime.of(2026, 1, 1, 0, 0);
        for (int i = 0; i < 5; i++) {
            limits.reserve("account" + i, "ip", start.plusMinutes(i));
        }
        var now = start.plusMinutes(4).plusNanos(500_000_000);
        var limit = assertThrows(AuthService.RateLimited.class,
                () -> limits.reserve("account4", "ip", now));
        assertEquals(3360, limit.getRetryAfterSeconds());
        var otherIp = assertThrows(AuthService.RateLimited.class,
                () -> limits.reserve("account4", "other", now));
        assertEquals(60, otherIp.getRetryAfterSeconds());
    }

    @Test
    void limitsBothAccountAndAddressAcrossAnHour() {
        var limits = new OtpService.SendLimits();
        var now = LocalDateTime.of(2026, 1, 1, 0, 0);
        limits.reserve("a", "ip1", now);
        assertThrows(ApiException.class, () -> limits.reserve("a", "ip2", now.plusSeconds(59)));
        assertThrows(ApiException.class, () -> limits.reserve("b", "ip1", now.plusSeconds(59)));
        for (int i = 1; i < 5; i++) {
            limits.reserve("a", "ip1", now.plusMinutes(i));
        }
        assertThrows(ApiException.class, () -> limits.reserve("a", "ip2", now.plusMinutes(5)));
        assertThrows(ApiException.class, () -> limits.reserve("b", "ip1", now.plusMinutes(5)));
        limits.reserve("a", "ip1", now.plusHours(1));
    }

    @Test
    void unknownPhoneGetsChallengeWithoutEmailOrDatabaseInsert() {
        var response = service.forgot("0901234567", "ip");
        assertEquals(OtpPurpose.RESET_PASSWORD, response.purpose());
        assertEquals("RATE_LIMITED", assertThrows(ApiException.class,
                () -> service.resend(response.challengeId(), "other")).getCode());
        var input = new VerifyOtpRequest(response.challengeId().toString(), "123456");
        for (int i = 1; i <= 6; i++) {
            assertEquals(i > 5 ? "OTP_ATTEMPTS_EXCEEDED" : "OTP_INVALID",
                    assertThrows(ApiException.class, () -> service.verify(input)).getCode());
        }
        assertEquals("OTP_ATTEMPTS_EXCEEDED", assertThrows(ApiException.class,
                () -> service.resend(response.challengeId(), "ip")).getCode());
        verify(challenges, never()).save(any());
        verifyNoInteractions(mail);
    }

    private User user(UserStatus status) {
        User user = new User("+84901234567", "an@example.com", "hash", "An");
        ReflectionTestUtils.setField(user, "id", 1L);
        ReflectionTestUtils.setField(user, "status", status);
        ReflectionTestUtils.setField(user, "createdAt", LocalDateTime.now(ZoneOffset.UTC).minusMinutes(2));
        when(users.findWithLockById(1L)).thenReturn(Optional.of(user));
        when(users.findById(1L)).thenReturn(Optional.of(user));
        when(challenges.save(any())).thenAnswer(call -> {
            OtpChallenge otp = call.getArgument(0);
            ReflectionTestUtils.setField(otp, "id", id);
            return otp;
        });
        return user;
    }

    @Test
    void registrationDefersEmailUntilCommit() {
        user(UserStatus.PENDING);
        TransactionSynchronizationManager.initSynchronization();
        try {
            assertEquals(id, service.issueRegistration(1L, "ip").challengeId());
            verify(challenges).invalidateActiveChallenges(1L, OtpPurpose.REGISTER);
            verifyNoInteractions(mail);
            TransactionSynchronizationManager.getSynchronizations().forEach(s -> s.afterCommit());
            verify(mail).enqueue(eq("an@example.com"), eq(OtpPurpose.REGISTER), matches("[0-9]{6}"));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void resetUsesVerifiedAddressAndDoesNotSendOnRollback() {
        var active = user(UserStatus.ACTIVE);
        when(users.findByPhoneNumberAndStatus("+84901234567", UserStatus.ACTIVE)).thenReturn(Optional.of(active));
        TransactionSynchronizationManager.initSynchronization();
        try {
            assertEquals(id, service.forgot("0901234567", "ip").challengeId());
            verify(challenges).invalidateActiveChallenges(1L, OtpPurpose.RESET_PASSWORD);
            TransactionSynchronizationManager.getSynchronizations().forEach(s -> s.afterCompletion(1));
            verifyNoInteractions(mail);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void resendPreservesAttemptsAndRotatesCode() {
        user(UserStatus.ACTIVE);
        var otp = prepare(OtpPurpose.RESET_PASSWORD, 2);
        otp.recordFailedAttempt(LocalDateTime.now(ZoneOffset.UTC));
        String old = otp.getCodeHash();
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.resend(id, "ip");
            assertNotEquals(old, otp.getCodeHash());
            assertEquals(1, otp.getAttempts());
            assertEquals(2, otp.getSendCount());
            assertEquals("RATE_LIMITED", assertThrows(ApiException.class,
                    () -> service.resend(id, "ip")).getCode());
            TransactionSynchronizationManager.getSynchronizations().forEach(s -> s.afterCommit());
            verify(mail).enqueue(eq("an@example.com"), eq(OtpPurpose.RESET_PASSWORD), matches("[0-9]{6}"));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }
}
