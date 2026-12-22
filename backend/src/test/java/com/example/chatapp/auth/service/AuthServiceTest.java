package com.example.chatapp.auth.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import com.example.chatapp.auth.dto.AuthDto.*;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.user.entity.User;
import com.example.chatapp.user.entity.UserStatus;
import com.example.chatapp.user.repository.UserRepository;

class AuthServiceTest {
    private static final String PHONE = "+84901234567";
    private static final String IP = "192.0.2.1";
    private final UserRepository users = mock(UserRepository.class);
    private final PasswordService passwords = mock(PasswordService.class);
    private final OtpService otp = mock(OtpService.class);
    private final SessionService sessions = mock(SessionService.class);
    private final PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
    private final AuthService service;
    private final RegisterRequest register = new RegisterRequest("0901234567", "Password1", "An", "a@example.com");
    private final LoginRequest login = new LoginRequest("0901234567", "Password1");

    AuthServiceTest() {
        when(passwords.encode(anyString())).thenReturn("dummy");
        service = new AuthService(users, passwords, otp, sessions, tx);
        when(passwords.encode("Password1")).thenReturn("hash");
        when(passwords.matches("Password1", "hash")).thenReturn(true);
        when(tx.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        when(otp.issueRegistration(anyLong(), anyString()))
                .thenReturn(RegisterResponse.of(UUID.randomUUID(), Instant.now().plusSeconds(300), 60));
        when(sessions.create(1L)).thenReturn(new RefreshTokenResponse("access", "refresh",
                Instant.now().plusSeconds(900), Instant.now().plusSeconds(3600)));
    }

    private User existing(UserStatus state) {
        var user = new User(PHONE, register.email(), "hash", "Original");
        ReflectionTestUtils.setField(user, "id", 1L);
        ReflectionTestUtils.setField(user, "createdAt", LocalDateTime.now(ZoneOffset.UTC).minusHours(1));
        ReflectionTestUtils.setField(user, "status", state);
        when(users.findByPhoneNumberOrEmail(PHONE, register.email())).thenReturn(List.of(user));
        when(users.findByPhoneNumber(PHONE)).thenReturn(Optional.of(user));
        when(users.findWithLockById(1L)).thenReturn(Optional.of(user));
        return user;
    }

    private void prepareInsert() {
        when(users.saveAndFlush(any(User.class))).thenAnswer(call -> {
            User user = call.getArgument(0);
            assertEquals(PHONE, user.getPhoneNumber());
            assertEquals("hash", user.getPasswordHash());
            assertEquals(UserStatus.PENDING, user.getStatus());
            ReflectionTestUtils.setField(user, "id", 2L);
            return user;
        });
    }

    @Test
    void registerCreatesPendingAccountAndChallengeTogether() {
        prepareInsert();
        assertNotNull(service.register(register, IP).challengeId());
        verify(otp).issueRegistration(2L, IP);
        verify(tx).commit(any());
        verifyNoInteractions(sessions);
    }

    @Test
    void failedOtpRollsBackInsert() {
        prepareInsert();
        when(otp.issueRegistration(2L, IP)).thenThrow(new IllegalStateException());
        assertThrows(IllegalStateException.class, () -> service.register(register, IP));
        verify(tx).rollback(any());
    }

    @Test
    void duplicateRegistrationRaceMapsToConflict() {
        when(users.saveAndFlush(any(User.class))).thenThrow(new DataIntegrityViolationException(
                "duplicate", new SQLException("duplicate", "23000", 1062)));
        assertEquals("CONFLICT", assertThrows(ApiException.class, () -> service.register(register, IP)).getCode());
        verifyNoInteractions(otp);
    }

    @Test
    void pendingRetryKeepsProfileAndRequiresOriginalCredentials() {
        var user = existing(UserStatus.PENDING);
        service.register(register, IP);
        assertEquals("Original", user.getDisplayName());
        verify(otp).issueRegistration(1L, IP);
        verify(users, never()).saveAndFlush(any());
        var wrong = new RegisterRequest(PHONE, "WrongPass1", "New", register.email());
        assertEquals(409, assertThrows(ApiException.class, () -> service.register(wrong, IP)).getStatus().value());
        verifyNoMoreInteractions(otp);
    }

    @Test
    void activeAccountConflicts() {
        existing(UserStatus.ACTIVE);
        assertEquals("CONFLICT", assertThrows(ApiException.class, () -> service.register(register, IP)).getCode());
        verifyNoInteractions(otp);
    }

    @Test
    void expiredPendingAccountReleasesRegistration() {
        var user = existing(UserStatus.PENDING);
        ReflectionTestUtils.setField(user, "createdAt", LocalDateTime.now(ZoneOffset.UTC).minusHours(24));
        prepareInsert();
        service.register(register, IP);
        verify(users).deleteExpiredPendingUser(eq(1L), any());
        verify(otp).issueRegistration(2L, IP);
    }

    @Test
    void loginIssuesSessionWithoutOtp() {
        existing(UserStatus.ACTIVE);
        var response = service.login(login, IP);
        assertEquals("access", response.accessToken());
        assertEquals("refresh", response.refreshToken());
        assertEquals("Original", response.user().displayName());
        assertNull(response.user().avatarFileId());
        verifyNoInteractions(otp);
    }

    @Test
    void validPendingCredentialsReturn403WithoutOtp() {
        existing(UserStatus.PENDING);
        var error = assertThrows(ApiException.class, () -> service.login(login, IP));
        assertEquals(403, error.getStatus().value());
        assertEquals("REGISTRATION_INCOMPLETE", error.getCode());
        verifyNoInteractions(otp, sessions);
    }

    @Test
    void unknownAndWrongCredentialsAreIndistinguishable() {
        var first = assertThrows(ApiException.class, () -> service.login(login, IP));
        verify(passwords).matches("Password1", "dummy");
        existing(UserStatus.ACTIVE);
        var second = assertThrows(ApiException.class,
                () -> service.login(new LoginRequest(PHONE, "wrong"), IP));
        assertEquals(first.getMessage(), second.getMessage());
        assertEquals("INVALID_CREDENTIALS", second.getCode());
        verifyNoInteractions(otp, sessions);
    }

    @Test
    void fifthFailureIs401ThenBlockEvenCorrectPasswordForSamePair() {
        existing(UserStatus.ACTIVE);
        for (int i = 0; i < 5; i++) {
            var error = assertThrows(ApiException.class,
                    () -> service.login(new LoginRequest(PHONE, "wrong"), IP));
            assertEquals(401, error.getStatus().value());
        }
        var limit = assertThrows(AuthService.RateLimited.class, () -> service.login(login, IP));
        assertEquals(429, limit.getStatus().value());
        assertTrue(limit.getRetryAfterSeconds() > 0);
        assertEquals("access", service.login(login, "192.0.2.2").accessToken());
    }

    @Test
    void failedLoginsShareAnAccountWindowAcrossAddresses() {
        existing(UserStatus.ACTIVE);
        for (int i = 1; i <= 10; i++) {
            String address = "192.0.2." + i;
            var failure = assertThrows(ApiException.class,
                    () -> service.login(new LoginRequest(PHONE, "wrong"), address));
            assertEquals(401, failure.getStatus().value());
        }
        assertThrows(AuthService.RateLimited.class, () -> service.login(login, "192.0.2.11"));
        verifyNoInteractions(sessions);
    }

    @Test
    void concurrentPasswordChangePreventsSessionCreation() {
        var user = existing(UserStatus.ACTIVE);
        when(users.findWithLockById(1L)).thenAnswer(call -> {
            user.replacePasswordHash("changed");
            return Optional.of(user);
        });
        assertEquals(401, assertThrows(ApiException.class, () -> service.login(login, IP)).getStatus().value());
        verifyNoInteractions(sessions);
        verify(tx).rollback(any());
    }

    @Test
    void perIpCeilingsAndWindowBoundary() {
        existing(UserStatus.ACTIVE);
        for (int i = 0; i < 30; i++) {
            service.login(login, IP);
        }
        assertThrows(AuthService.RateLimited.class, () -> service.login(login, IP));
        for (int i = 0; i < 5; i++) {
            assertEquals(409, assertThrows(ApiException.class, () -> service.register(register, IP)).getStatus().value());
        }
        var blocked = assertThrows(AuthService.RateLimited.class, () -> service.register(register, IP));
        assertTrue(blocked.getRetryAfterSeconds() > 0 && blocked.getRetryAfterSeconds() <= 300);
        assertEquals(409, assertThrows(ApiException.class, () -> service.register(register, "192.0.2.7"))
                .getStatus().value());
        var window = new AuthService.Window(1, 900);
        window.take(IP, 100);
        assertEquals(1, assertThrows(AuthService.RateLimited.class, () -> window.take(IP, 999)).getRetryAfterSeconds());
        window.take(IP, 1000);
    }

    @Test
    void registrationAttemptsExpireIndividuallyAfterFiveMinutes() {
        var window = new AuthService.Window(5, 300);
        for (int time = 0; time < 50; time += 10) window.take(IP, time);
        assertEquals(250, assertThrows(AuthService.RateLimited.class, () -> window.take(IP, 50))
                .getRetryAfterSeconds());
        assertEquals(1, assertThrows(AuthService.RateLimited.class, () -> window.take(IP, 299))
                .getRetryAfterSeconds());
        window.take(IP, 300);
        assertEquals(10, assertThrows(AuthService.RateLimited.class, () -> window.take(IP, 300))
                .getRetryAfterSeconds());
    }
}
