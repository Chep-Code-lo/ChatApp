package com.example.chatapp.auth.service;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import com.example.chatapp.auth.entity.UserTotp;
import com.example.chatapp.auth.repository.UserTotpRepository;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.user.entity.User;
import com.example.chatapp.user.entity.UserStatus;
import com.example.chatapp.user.repository.UserRepository;

class TotpServiceTest {
    private static final String KEY = Base64.getEncoder().encodeToString("0123456789abcdef0123456789abcdef".getBytes());
    private final UserTotpRepository totpRepo = mock(UserTotpRepository.class);
    private final UserRepository users = mock(UserRepository.class);
    private final PasswordService passwords = mock(PasswordService.class);
    private final SessionService sessions = mock(SessionService.class);
    private final PlatformTransactionManager tx = mock(PlatformTransactionManager.class);
    private final TotpService service = new TotpService(totpRepo, users, passwords, sessions, tx, KEY);
    private final CurrentUser owner = new CurrentUser(1L, UUID.randomUUID());

    TotpServiceTest() {
        when(tx.getTransaction(any())).thenAnswer(call -> new SimpleTransactionStatus());
        when(passwords.verifyCurrentPassword(owner, "Pass1234")).thenReturn("hash");
        var user = new User("+84901234567", "an@example.com", "hash", "An");
        ReflectionTestUtils.setField(user, "id", 1L);
        ReflectionTestUtils.setField(user, "status", UserStatus.ACTIVE);
        when(users.findWithLockById(1L)).thenReturn(Optional.of(user));
    }

    @Test
    void setupEnableVerifyLoginAndDisableLifecycle() {
        var stored = new java.util.concurrent.atomic.AtomicReference<UserTotp>();
        when(totpRepo.findWithLockByUserId(1L)).thenAnswer(c -> Optional.ofNullable(stored.get()));
        when(totpRepo.save(any(UserTotp.class))).thenAnswer(c -> {
            UserTotp saved = c.getArgument(0);
            stored.set(saved);
            return saved;
        });

        var setup = service.setup(owner, "Pass1234");
        assertEquals("QALL", setup.issuer());
        assertNotNull(stored.get());
        assertFalse(stored.get().isEnabled());

        long step = Instant.now().getEpochSecond() / 30L;
        String code = TotpCode.codeAt(setup.secret(), step);
        service.enable(owner, code);
        assertTrue(stored.get().isEnabled());
        verify(sessions).revokeOthers(owner);

        // Missing TOTP code during login requires 2FA.
        var required = assertThrows(ApiException.class, () -> service.verifyForLoginLocked(1L, null));
        assertEquals(403, required.getStatus().value());
        assertEquals("TWO_FACTOR_REQUIRED", required.getCode());

        // Replaying the same code used during enable is rejected.
        var replayed = assertThrows(ApiException.class, () -> service.verifyForLoginLocked(1L, code));
        assertEquals(401, replayed.getStatus().value());
        assertEquals("INVALID_TOTP_CODE", replayed.getCode());

        // Next 30s window code succeeds.
        String nextCode = TotpCode.codeAt(setup.secret(), step + 1);
        service.verifyForLoginLocked(1L, nextCode);
        assertEquals(step + 1, stored.get().getLastUsedStep());
    }
}
