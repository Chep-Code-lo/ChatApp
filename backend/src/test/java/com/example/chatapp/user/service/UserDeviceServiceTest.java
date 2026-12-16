package com.example.chatapp.user.service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import com.example.chatapp.auth.entity.AuthSession;
import com.example.chatapp.auth.repository.AuthSessionRepository;
import com.example.chatapp.auth.repository.UserDeviceRepository;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.user.dto.DeviceDto.RegisterDeviceRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.*;

class UserDeviceServiceTest {
    private final AuthSessionRepository sessions = mock(AuthSessionRepository.class);
    private final UserDeviceRepository devices = mock(UserDeviceRepository.class);
    private final UserDeviceService service = new UserDeviceService(sessions, devices);
    private final CurrentUser owner = new CurrentUser(7L, UUID.randomUUID());
    private final UUID device = UUID.randomUUID();
    private final RegisterDeviceRequest request = new RegisterDeviceRequest("ANDROID", "test-token");

    private AuthSession session(long userId, int expiresInHours) {
        var now = LocalDateTime.now(ZoneOffset.UTC);
        return new AuthSession(userId, "a".repeat(64), now.minusDays(1), now.plusHours(expiresInHours));
    }

    @Test
    void locksSessionBeforeWritingCurrentBinding() {
        when(sessions.findWithLockById(owner.sessionId())).thenReturn(Optional.of(session(7, 1)));
        service.register(owner, device, request);
        var order = inOrder(sessions, devices);
        order.verify(sessions).findWithLockById(owner.sessionId());
        order.verify(devices).upsertRegistration(device.toString(), 7L, owner.sessionId().toString(),
                "ANDROID", "test-token");
    }

    @Test
    void newAccountAndTokenUseSameDeviceKey() {
        var next = new CurrentUser(9L, UUID.randomUUID());
        when(sessions.findWithLockById(owner.sessionId())).thenReturn(Optional.of(session(7, 1)));
        when(sessions.findWithLockById(next.sessionId())).thenReturn(Optional.of(session(9, 1)));
        service.register(owner, device, request);
        service.register(next, device, new RegisterDeviceRequest("ANDROID", "replacement"));
        verify(devices).upsertRegistration(device.toString(), 9L, next.sessionId().toString(),
                "ANDROID", "replacement");
    }

    @Test
    void rejectsMissingSession() {
        assertUnauthorized();
    }

    @Test
    void rejectsExpiredSession() {
        when(sessions.findWithLockById(owner.sessionId())).thenReturn(Optional.of(session(7, -1)));
        assertUnauthorized();
    }

    @Test
    void rejectsDifferentSessionOwner() {
        when(sessions.findWithLockById(owner.sessionId())).thenReturn(Optional.of(session(8, 1)));
        assertUnauthorized();
    }

    private void assertUnauthorized() {
        var error = assertThrows(ApiException.class, () -> service.register(owner, device, request));
        assertEquals(HttpStatus.UNAUTHORIZED, error.getStatus());
        assertEquals("UNAUTHORIZED", error.getCode());
        verifyNoInteractions(devices);
    }

    @Test
    void repeatedDeleteIsScopedToAccountAndSession() {
        when(devices.deleteRegistration(device, 7L, owner.sessionId())).thenReturn(1, 0);
        service.unregister(owner, device);
        service.unregister(owner, device);
        verify(devices, times(2)).deleteRegistration(device, 7L, owner.sessionId());
        verifyNoMoreInteractions(devices);
    }
}
