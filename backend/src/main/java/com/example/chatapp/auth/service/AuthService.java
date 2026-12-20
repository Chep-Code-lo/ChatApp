package com.example.chatapp.auth.service;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.chatapp.auth.dto.AuthDto.LoginProfile;
import com.example.chatapp.auth.dto.AuthDto.LoginRequest;
import com.example.chatapp.auth.dto.AuthDto.LoginResponse;
import com.example.chatapp.auth.dto.AuthDto.RegisterRequest;
import com.example.chatapp.auth.dto.AuthDto.RegisterResponse;
import com.example.chatapp.auth.validation.PasswordPolicy;
import com.example.chatapp.auth.validation.PhoneNumberNormalizer;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.user.entity.User;
import com.example.chatapp.user.entity.UserStatus;
import com.example.chatapp.user.repository.UserRepository;

@Service
public class AuthService {
    private final UserRepository users;
    private final PasswordService passwords;
    private final OtpService otp;
    private final SessionService sessions;
    private final Optional<TotpService> totp;
    private final TransactionTemplate transaction;
    private final String dummyHash;
    private final Window registrations = new Window(5, 3600);
    private final Window logins = new Window(30, 900);
    private final Window failures = new Window(5, 900);
    private final Object[] stripes = new Object[256];

    public AuthService(UserRepository users, PasswordService passwords, OtpService otp,
            SessionService sessions, PlatformTransactionManager manager) {
        this(users, passwords, otp, sessions, manager, Optional.empty());
    }

    @Autowired
    public AuthService(UserRepository users, PasswordService passwords, OtpService otp,
            SessionService sessions, PlatformTransactionManager manager, Optional<TotpService> totp) {
        this.users = users;
        this.passwords = passwords;
        this.otp = otp;
        this.sessions = sessions;
        this.totp = totp;
        this.transaction = new TransactionTemplate(manager);
        this.dummyHash = passwords.encode("Aa1" + UUID.randomUUID());
        for (int i = 0; i < stripes.length; i++) {
            stripes[i] = new Object();
        }
    }

    public RegisterResponse register(RegisterRequest request, String ip) {
        registrations.take(ip, seconds());
        String phone = PhoneNumberNormalizer.normalize(request.phoneNumber());
        PasswordPolicy.validate(request.password());
        String email = request.email();
        if (!StandardCharsets.US_ASCII.newEncoder().canEncode(email)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Email không hợp lệ.");
        }

        var matches = users.findByPhoneNumberOrEmail(phone, email);
        User pending = null;
        for (User user : matches) {
            if (expired(user)) {
                removeExpired(user);
                continue;
            }
            if (pending != null || user.getStatus() != UserStatus.PENDING
                    || !phone.equals(user.getPhoneNumber()) || !email.equalsIgnoreCase(user.getEmail())) {
                throw conflict();
            }
            pending = user;
        }
        if (pending != null) {
            return resume(pending, request.password(), ip);
        }

        String encoded = passwords.encode(request.password());
        return transaction.execute(status -> {
            User user = new User(phone, email, encoded, request.displayName());
            try {
                users.saveAndFlush(user);
            } catch (DataIntegrityViolationException ex) {
                // MySQL duplicate key when another registration wins the race.
                if (ex.getMostSpecificCause() instanceof SQLException sql && sql.getErrorCode() == 1062) {
                    throw conflict();
                }
                throw ex;
            }
            return otp.issueRegistration(user.getId(), ip);
        });
    }

    private RegisterResponse resume(User pending, String password, String ip) {
        if (!passwords.matches(password, pending.getPasswordHash())) {
            throw conflict();
        }
        return transaction.execute(status -> {
            User locked = users.findWithLockById(pending.getId()).orElseThrow(AuthService::conflict);
            if (locked.getStatus() != UserStatus.PENDING || expired(locked)
                    || !locked.getPasswordHash().equals(pending.getPasswordHash())) {
                throw conflict();
            }
            return otp.issueRegistration(locked.getId(), ip);
        });
    }

    public LoginResponse login(LoginRequest request, String ip) {
        logins.take(ip, seconds());
        String phone = PhoneNumberNormalizer.normalize(request.phoneNumber());
        String key = phone + "|" + ip;
        // Serialize attempts for a pair without holding a database lock during Argon2.
        synchronized (stripes[Math.floorMod(key.hashCode(), stripes.length)]) {
            failures.check(key, seconds());
            User user = users.findByPhoneNumber(phone).orElse(null);
            boolean valid = passwords.matches(request.password(), user == null ? dummyHash : user.getPasswordHash());
            if (user != null && expired(user)) {
                removeExpired(user);
                valid = false;
            }
            if (!valid || user == null || user.getStatus() == UserStatus.DISABLED) {
                failures.take(key, seconds());
                throw invalidCredentials();
            }
            if (user.getStatus() == UserStatus.PENDING) {
                failures.clear(key);
                throw new ApiException(HttpStatus.FORBIDDEN, "REGISTRATION_INCOMPLETE",
                        "Bạn chưa hoàn tất đăng ký. Vui lòng hoàn tất đăng ký trước khi đăng nhập.");
            }

            String verifiedHash = user.getPasswordHash();
            LoginResponse response;
            try {
                response = transaction.execute(status -> {
                    User locked = users.findWithLockById(user.getId()).orElseThrow(AuthService::invalidCredentials);
                    if (locked.getStatus() != UserStatus.ACTIVE || !verifiedHash.equals(locked.getPasswordHash())) {
                        throw invalidCredentials();
                    }
                    if (totp.isPresent()) {
                        totp.get().verifyForLoginLocked(locked.getId(), request.totpCode());
                    }
                    var pair = sessions.create(locked.getId());
                    var profile = new LoginProfile(locked.getId().toString(), locked.getDisplayName(),
                            Objects.toString(locked.getAvatarFileId(), null));
                    return new LoginResponse(pair.accessToken(), pair.refreshToken(), profile);
                });
            } catch (ApiException ex) {
                if ("INVALID_TOTP_CODE".equals(ex.getCode())) {
                    failures.take(key, seconds());
                }
                throw ex;
            }
            failures.clear(key);
            return response;
        }
    }

    private static boolean expired(User user) {
        return user.getStatus() == UserStatus.PENDING && !user.getCreatedAt().isAfter(cutoff());
    }

    private static LocalDateTime cutoff() {
        return LocalDateTime.now(ZoneOffset.UTC).minusHours(24);
    }

    private void removeExpired(User user) {
        transaction.executeWithoutResult(status -> users.deleteExpiredPendingUser(user.getId(), cutoff()));
    }

    private static ApiException conflict() {
        return new ApiException(HttpStatus.CONFLICT, "CONFLICT", "Số điện thoại hoặc email đã được sử dụng.");
    }

    private static ApiException invalidCredentials() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS",
                "Số điện thoại hoặc mật khẩu không chính xác.");
    }

    private static long seconds() {
        return Instant.now().getEpochSecond();
    }

    public static final class RateLimited extends ApiException {
        private final long retryAfterSeconds;

        public RateLimited(long retryAfterSeconds) {
            super(HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Vui lòng thử lại sau.");
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public long getRetryAfterSeconds() {
            return retryAfterSeconds;
        }
    }

    // Single-instance sliding windows ordered by the last accepted attempt.
    static final class Window {
        private final int max;
        private final long duration;
        private final LinkedHashMap<String, ArrayDeque<Long>> attempts = new LinkedHashMap<>();

        Window(int max, long duration) {
            this.max = max;
            this.duration = duration;
        }

        synchronized void check(String key, long now) {
            if (key == null || key.isBlank()) {
                throw new RateLimited(1);
            }
            long cutoff = now - duration;
            while (!attempts.isEmpty() && attempts.firstEntry().getValue().getLast() <= cutoff) {
                attempts.pollFirstEntry();
            }
            var times = attempts.get(key);
            if (times == null) {
                if (attempts.size() >= 100_000) {
                    throw new RateLimited(1);
                }
                return;
            }
            while (!times.isEmpty() && times.getFirst() <= cutoff) {
                times.removeFirst();
            }
            if (times.isEmpty()) {
                attempts.remove(key);
            } else if (times.size() >= max) {
                throw new RateLimited(times.getFirst() + duration - now);
            }
        }

        synchronized void take(String key, long now) {
            check(key, now);
            var times = attempts.computeIfAbsent(key, ignored -> new ArrayDeque<>());
            times.addLast(now);
            attempts.putLast(key, times);
        }

        synchronized void clear(String key) {
            attempts.remove(key);
        }
    }
}
