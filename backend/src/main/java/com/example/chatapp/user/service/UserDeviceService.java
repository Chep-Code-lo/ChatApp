package com.example.chatapp.user.service;

import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.chatapp.auth.repository.AuthSessionRepository;
import com.example.chatapp.auth.repository.UserDeviceRepository;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.user.dto.DeviceDto.RegisterDeviceRequest;

@Service
public class UserDeviceService {
    private final AuthSessionRepository sessions;
    private final UserDeviceRepository devices;

    public UserDeviceService(AuthSessionRepository sessions, UserDeviceRepository devices) {
        this.sessions = sessions;
        this.devices = devices;
    }

    @Transactional
    public void register(CurrentUser owner, UUID deviceId, RegisterDeviceRequest request) {
        // Logout locks the session before deleting registrations. Keep the same lock order.
        sessions.findWithLockById(owner.sessionId())
                .filter(session -> owner.userId().equals(session.getUserId()))
                .filter(session -> session.isActive(LocalDateTime.now(ZoneOffset.UTC)))
                .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED,
                        "UNAUTHORIZED", "Vui lòng đăng nhập lại."));

        devices.upsertRegistration(deviceId.toString(), owner.userId(), owner.sessionId().toString(),
                request.platform(), request.fcmToken());
    }

    @Transactional
    public void unregister(CurrentUser owner, UUID deviceId) {
        devices.deleteRegistration(deviceId, owner.userId(), owner.sessionId());
    }
}
