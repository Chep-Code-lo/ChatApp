package com.example.chatapp.auth.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Duration;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.AnnotationTransactionAttributeSource;

import com.example.chatapp.auth.entity.AuthSession;
import com.example.chatapp.auth.repository.AuthSessionRepository;
import com.example.chatapp.auth.repository.UserDeviceRepository;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;

class SessionServiceTest {
    private final AuthSessionRepository sessions = mock(AuthSessionRepository.class);
    private final UserDeviceRepository devices = mock(UserDeviceRepository.class);
    private final ApplicationEventPublisher events = mock(ApplicationEventPublisher.class);
    private final UUID id = UUID.randomUUID();
    private final SessionService service = new SessionService(sessions, devices, events,
            Base64.getEncoder().encodeToString(new byte[32]));
    private AuthSession saved;

    SessionServiceTest() {
        when(sessions.save(any())).thenAnswer(call -> {
            saved = call.getArgument(0);
            ReflectionTestUtils.setField(saved, "id", id);
            return saved;
        });
        when(sessions.findWithLockById(id)).thenAnswer(call -> Optional.ofNullable(saved));
    }

    @Test
    void validatesSignedTokenAndChecksSessionEveryTime() {
        var pair = service.create(1);
        assertEquals(Duration.ofMinutes(15), Duration.between(saved.getCreatedAt().toInstant(ZoneOffset.UTC),
                pair.accessTokenExpiresAt()));
        assertEquals(Duration.ofDays(30), Duration.between(saved.getCreatedAt().toInstant(ZoneOffset.UTC),
                pair.refreshTokenExpiresAt()));
        assertTrue(saved.getRefreshTokenHash().matches("[0-9a-f]{64}"));
        when(sessions.existsByIdAndUserIdAndRevokedAtIsNullAndExpiresAtAfter(eq(id), eq(1L), any()))
                .thenReturn(true, false);
        assertEquals(new CurrentUser(1L, id), service.verify(pair.accessToken()));
        assertThrows(BadCredentialsException.class, () -> service.verify(pair.accessToken()));
    }

    @Test
    void rejectsWrongTypeAndTamperingWithoutRevocation() {
        var pair = service.create(1);
        assertThrows(BadCredentialsException.class, () -> service.verify(pair.refreshToken()));
        assertThrows(ApiException.class, () -> service.refresh(pair.accessToken()));
        String token = pair.refreshToken();
        int start = token.lastIndexOf('.') + 1;
        String forged = token.substring(0, start) + (token.charAt(start) == 'a' ? 'b' : 'a')
                + token.substring(start + 1);
        assertThrows(ApiException.class, () -> service.refresh(forged));
        service.logout(forged);
        verify(sessions, never()).revokeSession(any(), any(), any());
    }

    @Test
    void replayTwoGenerationsBackCommitsRevocation() throws Exception {
        var first = service.create(1);
        String original = saved.getRefreshTokenHash();
        var second = service.refresh(first.refreshToken());
        assertEquals(original, saved.getPrevRefreshTokenHash());
        assertNotEquals(first.refreshToken(), second.refreshToken());
        var third = service.refresh(second.refreshToken());
        assertEquals(first.refreshTokenExpiresAt(), third.refreshTokenExpiresAt());
        when(sessions.revokeSession(eq(id), eq(1L), any())).thenReturn(1);
        var error = assertThrows(ApiException.class, () -> service.refresh(first.refreshToken()));
        assertEquals(401, error.getStatus().value());
        var attr = new AnnotationTransactionAttributeSource().getTransactionAttribute(
                SessionService.class.getMethod("refresh", String.class), SessionService.class);
        assertNotNull(attr);
        assertFalse(attr.rollbackOn(error));
        verify(devices).deleteBySession(id, 1L);
        verify(events).publishEvent(new SessionService.Revoked(1, id, null));
    }

    @Test
    void logoutIsIdempotent() {
        var pair = service.create(1);
        when(sessions.revokeSession(eq(id), eq(1L), any())).thenReturn(1, 0);
        service.logout(pair.refreshToken());
        service.logout(pair.refreshToken());
        service.logout("invalid");
        verify(devices).deleteBySession(id, 1L);
        verify(events).publishEvent(new SessionService.Revoked(1, id, null));
    }

    @Test
    void refusesRevokedSession() {
        var pair = service.create(1);
        ReflectionTestUtils.setField(saved, "revokedAt", saved.getCreatedAt());
        assertThrows(ApiException.class, () -> service.refresh(pair.refreshToken()));
        verifyNoInteractions(devices);
    }

    @Test
    void revocationScopesMatchDeviceCleanup() {
        service.revokeOthers(new CurrentUser(1L, id));
        verify(sessions).revokeOtherSessions(eq(1L), eq(id), any());
        verify(devices).deleteOtherSessionsByUser(1L, id);
        service.revokeAll(1L);
        verify(sessions).revokeAllSessions(eq(1L), any());
        verify(devices).deleteAllByUser(1L);
    }

    @Test
    void expiredSignedRefreshIsRejectedBeforeLookup() {
        service.create(1);
        var past = java.time.Instant.now().minusSeconds(120);
        String expired = ReflectionTestUtils.invokeMethod(service, "sign", saved,
                "refresh", past, past.plusSeconds(60));
        assertEquals("TOKEN_EXPIRED", assertThrows(ApiException.class,
                () -> service.refresh(expired)).getCode());
        verify(sessions, never()).findWithLockById(any());
    }

    @Test
    void noFallbackSigningSecret() {
        var disabled = new SessionService(sessions, devices, events, "");
        assertEquals(503, assertThrows(ApiException.class, () -> disabled.create(1)).getStatus().value());
        verify(sessions, never()).save(any());
    }
}
