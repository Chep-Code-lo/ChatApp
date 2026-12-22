package com.example.chatapp.auth.service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.chatapp.auth.dto.PasswordDto.ResetPasswordRequest;
import com.example.chatapp.auth.entity.OtpPurpose;
import com.example.chatapp.auth.entity.OtpStatus;
import com.example.chatapp.auth.repository.AuthSessionRepository;
import com.example.chatapp.auth.repository.OtpChallengeRepository;
import com.example.chatapp.auth.validation.PasswordPolicy;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.user.entity.UserStatus;
import com.example.chatapp.user.repository.UserRepository;

@Service
public class PasswordService {
    public record AccountDisabled(long userId, Long avatar, Long cover) {}

    private final ApplicationEventPublisher events;
    private final UserRepository users;
    private final OtpChallengeRepository challenges;
    private final AuthSessionRepository authSessions;
    private final OtpService otp;
    private final SessionService sessions;
    private final TransactionTemplate transaction;
    private final AuthService.Window changeFailures = new AuthService.Window(5, 15 * 60);
    private final Object[] changeLocks = java.util.stream.IntStream.range(0, 1024)
            .mapToObj(i -> new Object()).toArray();

    public PasswordService(UserRepository users, OtpChallengeRepository challenges,
            AuthSessionRepository authSessions, OtpService otp, SessionService sessions,
            PlatformTransactionManager manager, ApplicationEventPublisher events) {
        this.events = events;
        this.users = users;
        this.challenges = challenges;
        this.authSessions = authSessions;
        this.otp = otp;
        this.sessions = sessions;
        this.transaction = new TransactionTemplate(manager);
    }

    private final Argon2PasswordEncoder encoder = new Argon2PasswordEncoder(16, 32, 1, 65536, 3);

    String encode(String password) {
        PasswordPolicy.validate(password);
        return encoder.encode(password);
    }

    boolean matches(String password, String encoded) {
        return password != null && encoded != null && encoder.matches(password, encoded);
    }

    public void reset(ResetPasswordRequest request) {
        PasswordPolicy.validate(request.newPassword());
        String digest = otp.resetTokenHash(request.resetToken());
        var info = challenges.findByResetTokenHash(digest).orElseThrow(PasswordService::invalidToken);
        checkToken(info.getResetTokenUsedAt(), info.getResetTokenExpiresAt(), now());

        // Hash before taking locks. The locked checks below are authoritative.
        String encoded = encoder.encode(request.newPassword());
        transaction.executeWithoutResult(status -> {
            var user = users.findWithLockById(info.getUserId())
                    .filter(u -> u.getStatus() == UserStatus.ACTIVE)
                    .orElseThrow(PasswordService::invalidToken);
            var challenge = challenges.findWithLockByResetTokenHash(digest)
                    .filter(c -> user.getId().equals(c.getUserId())
                            && c.getPurpose() == OtpPurpose.RESET_PASSWORD
                            && c.getStatus() == OtpStatus.CONSUMED)
                    .orElseThrow(PasswordService::invalidToken);
            var time = now();
            checkToken(challenge.getResetTokenUsedAt(), challenge.getResetTokenExpiresAt(), time);
            challenge.markResetTokenUsed(time);
            user.replacePasswordHash(encoded);
            sessions.revokeAll(user.getId());
        });
    }

    public void change(CurrentUser owner, String currentPassword, String newPassword) {
        String previous = verifyCurrentPassword(owner, currentPassword);
        String encoded = encode(newPassword);
        transaction.executeWithoutResult(status -> {
            var user = users.findWithLockById(owner.userId())
                    .filter(u -> u.getStatus() == UserStatus.ACTIVE)
                    .orElseThrow(PasswordService::unauthorized);
            if (!previous.equals(user.getPasswordHash())) {
                throw wrongPassword();
            }
            authSessions.findWithLockById(owner.sessionId())
                    .filter(s -> owner.userId().equals(s.getUserId()) && s.isActive(now()))
                    .orElseThrow(PasswordService::unauthorized);
            user.replacePasswordHash(encoded);
            sessions.revokeOthers(owner);
        });
    }

    public void deactivate(CurrentUser owner, String currentPassword) {
        String previous = verifyCurrentPassword(owner, currentPassword);
        transaction.executeWithoutResult(status -> {
            var user = users.findWithLockById(owner.userId())
                    .filter(u -> u.getStatus() == UserStatus.ACTIVE)
                    .orElseThrow(PasswordService::unauthorized);
            if (!previous.equals(user.getPasswordHash())) {
                throw wrongPassword();
            }
            authSessions.findWithLockById(owner.sessionId())
                    .filter(s -> owner.userId().equals(s.getUserId()) && s.isActive(now()))
                    .orElseThrow(PasswordService::unauthorized);
            var owned = users.lockOwnedGroupNames(owner.userId());
            if (!owned.isEmpty()) {
                throw new ApiException(HttpStatus.CONFLICT, "OWNER_MUST_TRANSFER", String.join("\n", owned));
            }
            var disabled = new AccountDisabled(owner.userId(), user.getAvatarFileId(), user.getCoverFileId());
            user.disable();
            events.publishEvent(disabled);
            sessions.revokeAll(owner.userId());
        });
    }

    String verifyCurrentPassword(CurrentUser owner, String currentPassword) {
        String key = owner.userId().toString();
        // Serialize checks for the same user across sessions, outside the database transaction.
        synchronized (changeLocks[Math.floorMod(owner.userId().hashCode(), changeLocks.length)]) {
            changeFailures.check(key, Instant.now().getEpochSecond());
            String previous = users.findById(owner.userId())
                    .filter(u -> u.getStatus() == UserStatus.ACTIVE)
                    .orElseThrow(PasswordService::unauthorized).getPasswordHash();
            if (!matches(currentPassword, previous)) {
                changeFailures.take(key, Instant.now().getEpochSecond());
                throw wrongPassword();
            }
            return previous;
        }
    }

    private static LocalDateTime now() {
        return LocalDateTime.now(ZoneOffset.UTC);
    }

    private static void checkToken(LocalDateTime used, LocalDateTime expires, LocalDateTime time) {
        if (used != null || expires == null) {
            throw invalidToken();
        }
        if (!time.isBefore(expires)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "OTP_EXPIRED", "Mã đặt lại mật khẩu đã hết hạn.");
        }
    }

    private static ApiException invalidToken() {
        return new ApiException(HttpStatus.BAD_REQUEST, "OTP_INVALID", "Mã đặt lại mật khẩu không hợp lệ.");
    }

    private static ApiException wrongPassword() {
        return new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CURRENT_PASSWORD",
                "Mật khẩu hiện tại không chính xác.");
    }

    private static ApiException unauthorized() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Vui lòng đăng nhập lại.");
    }
}
