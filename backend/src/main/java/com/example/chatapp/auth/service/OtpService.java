package com.example.chatapp.auth.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.example.chatapp.auth.dto.OtpDto.PasswordResetOtpResponse;
import com.example.chatapp.auth.dto.OtpDto.VerifyOtpRequest;
import com.example.chatapp.auth.dto.AuthDto.RegisterResponse;
import com.example.chatapp.auth.dto.PasswordDto.ForgotPasswordResponse;
import com.example.chatapp.auth.validation.PhoneNumberNormalizer;
import com.example.chatapp.user.entity.User;
import com.example.chatapp.user.entity.UserStatus;
import com.example.chatapp.auth.entity.OtpChallenge;
import com.example.chatapp.auth.entity.OtpPurpose;
import com.example.chatapp.auth.entity.OtpStatus;
import com.example.chatapp.auth.repository.OtpChallengeRepository;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.user.repository.UserRepository;
import com.example.chatapp.user.repository.UserSettingsRepository;

@Service
public class OtpService {

    public interface MailQueue {
        void enqueue(String email, OtpPurpose purpose, String code);
    }

    private final Optional<MailQueue> mail;
    private final SendLimits limits = new SendLimits();

    private final OtpChallengeRepository challenges;
    private final UserRepository users;
    private final UserSettingsRepository settings;
    private final SecureRandom random = new SecureRandom();
    private final String encodedKey;

    public OtpService(OtpChallengeRepository challenges, UserRepository users,
            UserSettingsRepository settings, @Value("${OTP_HMAC_KEY:}") String encodedKey,
            Optional<MailQueue> mail) {
        this.challenges = challenges;
        this.users = users;
        this.settings = settings;
        this.encodedKey = encodedKey;
        this.mail = mail;
    }

    // Called only after AuthService has checked registration credentials.
    @Transactional
    public RegisterResponse issueRegistration(long userId, String ip) {
        User user = users.findWithLockById(userId).orElseThrow(OtpService::invalid);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        checkPending(user, now);
        String account = accountKey(user.getPhoneNumber());
        requireMail();
        limits.reserve(account, ip, now);
        OtpChallenge otp = issue(user, OtpPurpose.REGISTER, now);
        return RegisterResponse.of(otp.getId(), otp.getExpiresAt().toInstant(ZoneOffset.UTC), 60);
    }

    @Transactional
    public ForgotPasswordResponse forgot(String phoneNumber, String ip) {
        String phone = PhoneNumberNormalizer.normalize(phoneNumber);
        String account = accountKey(phone);
        requireMail();
        var user = users.findByPhoneNumberAndStatus(phone, UserStatus.ACTIVE)
                .flatMap(found -> users.findWithLockById(found.getId()))
                .filter(found -> found.getStatus() == UserStatus.ACTIVE);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        limits.reserve(account, ip, now);
        UUID id = user.map(u -> issue(u, OtpPurpose.RESET_PASSWORD, now).getId())
                .orElseGet(() -> limits.decoy(account, now));
        return ForgotPasswordResponse.of(id);
    }

    private OtpChallenge issue(User user, OtpPurpose purpose, LocalDateTime now) {
        challenges.invalidateActiveChallenges(user.getId(), purpose);
        String code = generateCode();
        var otp = new OtpChallenge(user.getId(), purpose, codeHash(user.getId(), purpose, code),
                now, now.plusMinutes(5));
        challenges.save(otp);
        afterCommit(user.getEmail(), purpose, code);
        return otp;
    }

    @Transactional
    public void resend(UUID id, String ip) {
        var found = challenges.findWithLockById(id);
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if (found.isEmpty()) {
            requireMail();
            limits.resendDecoy(id, ip, now);
            return;
        }
        var otp = found.get();
        if (otp.getStatus() == OtpStatus.LOCKED) {
            throw new WrongCode(true);
        }
        if (otp.getStatus() != OtpStatus.ACTIVE) {
            throw invalid();
        }
        User user = users.findById(otp.getUserId()).orElseThrow(OtpService::invalid);
        if (otp.getPurpose() == OtpPurpose.REGISTER) {
            checkPending(user, now);
        } else if (user.getStatus() != UserStatus.ACTIVE) {
            throw invalid();
        }
        requireMail();
        limits.reserve(accountKey(user.getPhoneNumber()), ip, now, otp.getLastSentAt().plusSeconds(60));
        String code;
        String digest;
        do {
            code = generateCode();
            digest = codeHash(user.getId(), otp.getPurpose(), code);
        } while (digest.equals(otp.getCodeHash()));
        otp.resend(digest, now);
        afterCommit(user.getEmail(), otp.getPurpose(), code);
    }

    private static void checkPending(User user, LocalDateTime now) {
        if (user.getStatus() != UserStatus.PENDING || !user.getCreatedAt().isAfter(now.minusHours(24))) {
            throw expired();
        }
    }

    private String accountKey(String phone) {
        return hash(newMac(), "account:" + phone);
    }

    private MailQueue requireMail() {
        return mail.orElseThrow(() -> new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                "UPSTREAM_UNAVAILABLE", "Dịch vụ gửi OTP tạm thời không khả dụng."));
    }

    private void afterCommit(String email, OtpPurpose purpose, String code) {
        MailQueue queue = requireMail();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                queue.enqueue(email, purpose, code);
            }
        });
    }

    // Only a wrong guess must commit the updated attempts counter.
    @Transactional(noRollbackFor = WrongCode.class)
    public Optional<PasswordResetOtpResponse> verify(VerifyOtpRequest request) {
        UUID id = UUID.fromString(request.challengeId());
        Mac mac = newMac();
        OtpChallenge otp = challenges.findWithLockById(id).orElseThrow(
                () -> limits.rejectDecoy(id, LocalDateTime.now(ZoneOffset.UTC)));
        LocalDateTime now = LocalDateTime.now(ZoneOffset.UTC);
        if (otp.getStatus() == OtpStatus.LOCKED) {
            throw new WrongCode(true);
        }
        if (otp.getStatus() != OtpStatus.ACTIVE) {
            throw invalid();
        }
        if (otp.isExpired(now)) {
            throw expired();
        }

        String actual = codeHash(mac, otp.getUserId(), otp.getPurpose(), request.code());
        if (!MessageDigest.isEqual(actual.getBytes(StandardCharsets.US_ASCII),
                otp.getCodeHash().getBytes(StandardCharsets.US_ASCII))) {
            otp.recordFailedAttempt(now);
            throw new WrongCode(otp.getStatus() == OtpStatus.LOCKED);
        }

        if (otp.getPurpose() == OtpPurpose.REGISTER) {
            // activatePendingUser flushes and clears the persistence context.
            otp.consumeRegistration(now);
            if (users.activatePendingUser(otp.getUserId(), now.minusHours(24)) != 1) {
                throw expired();
            }
            settings.insertDefaults(otp.getUserId());
            return Optional.empty();
        }

        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        otp.consumeForPasswordReset(hash(mac, "reset:" + token), now);
        return Optional.of(new PasswordResetOtpResponse(token));
    }

    String generateCode() {
        return String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
    }

    String codeHash(long userId, OtpPurpose purpose, String code) {
        return codeHash(newMac(), userId, purpose, code);
    }

    String resetTokenHash(String token) {
        return hash(newMac(), "reset:" + token);
    }

    private static String codeHash(Mac mac, long userId, OtpPurpose purpose, String code) {
        return hash(mac, "otp:" + userId + ":" + purpose.name() + ":" + code);
    }

    private static String hash(Mac mac, String value) {
        return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
    }

    private Mac newMac() {
        try {
            byte[] key = Base64.getDecoder().decode(encodedKey);
            if (key.length < 32) {
                throw new IllegalArgumentException();
            }
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            return mac;
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
                    "Dịch vụ xác minh tạm thời không khả dụng.");
        }
    }

    private static AuthService.RateLimited limitedUntil(LocalDateTime now, LocalDateTime next) {
        long nanos = java.time.Duration.between(now, next).toNanos();
        return new AuthService.RateLimited(Math.ceilDiv(nanos, 1_000_000_000L));
    }

    // Single-instance sliding windows. Never evict live limits to make room.
    static final class SendLimits {
        private static final int MAX_KEYS = 100_000;
        private final LinkedHashMap<String, ArrayDeque<LocalDateTime>> windows = new LinkedHashMap<>();
        private final LinkedHashMap<UUID, Decoy> decoys = new LinkedHashMap<>();
        private final java.util.Map<String, UUID> current = new java.util.HashMap<>();

        void reserve(String account, String ip, LocalDateTime now) {
            reserve(account, ip, now, now);
        }

        private synchronized void reserve(String account, String ip, LocalDateTime now, LocalDateTime earliest) {
            if (ip == null || ip.isBlank()) {
                throw new AuthService.RateLimited(1);
            }
            LocalDateTime cutoff = now.minusHours(1);
            while (!windows.isEmpty() && (windows.firstEntry().getValue().isEmpty()
                    || !windows.firstEntry().getValue().getLast().isAfter(cutoff))) {
                windows.pollFirstEntry();
            }
            String address = "ip:" + ip;
            var byAccount = recent(account, cutoff);
            var byIp = recent(address, cutoff);
            var next = nextAllowed(byIp, nextAllowed(byAccount, earliest));
            if (now.isBefore(next)) {
                throw limitedUntil(now, next);
            }
            if (windows.size() + (byAccount.isEmpty() ? 1 : 0) + (byIp.isEmpty() ? 1 : 0) > MAX_KEYS) {
                throw new AuthService.RateLimited(1);
            }
            byAccount.addLast(now);
            byIp.addLast(now);
            windows.putLast(account, byAccount);
            windows.putLast(address, byIp);
        }

        private ArrayDeque<LocalDateTime> recent(String key, LocalDateTime cutoff) {
            var times = windows.get(key);
            if (times == null) {
                return new ArrayDeque<>();
            }
            while (!times.isEmpty() && !times.getFirst().isAfter(cutoff)) {
                times.removeFirst();
            }
            return times;
        }

        private static LocalDateTime nextAllowed(ArrayDeque<LocalDateTime> times, LocalDateTime earliest) {
            if (!times.isEmpty() && times.getLast().plusSeconds(60).isAfter(earliest)) {
                earliest = times.getLast().plusSeconds(60);
            }
            if (times.size() >= 5 && times.getFirst().plusHours(1).isAfter(earliest)) {
                earliest = times.getFirst().plusHours(1);
            }
            return earliest;
        }

        private static final class Decoy {
            final String account;
            LocalDateTime sent;
            int attempts;

            Decoy(String account, LocalDateTime sent) {
                this.account = account;
                this.sent = sent;
            }
        }

        synchronized UUID decoy(String account, LocalDateTime now) {
            while (!decoys.isEmpty() && !decoys.firstEntry().getValue().sent.isAfter(now.minusHours(1))) {
                var old = decoys.pollFirstEntry();
                current.remove(old.getValue().account, old.getKey());
            }
            UUID id = UUID.randomUUID();
            UUID previous = current.put(account, id);
            if (previous != null) {
                decoys.remove(previous);
            }
            decoys.put(id, new Decoy(account, now));
            return id;
        }

        synchronized ApiException rejectDecoy(UUID id, LocalDateTime now) {
            var fake = decoys.get(id);
            if (fake == null) {
                return invalid();
            }
            if (fake.attempts > 5) {
                return new WrongCode(true);
            }
            if (!now.isBefore(fake.sent.plusMinutes(5))) {
                return expired();
            }
            return new WrongCode(++fake.attempts > 5);
        }

        synchronized void resendDecoy(UUID id, String ip, LocalDateTime now) {
            var fake = decoys.get(id);
            if (fake == null) {
                throw invalid();
            }
            if (fake.attempts > 5) {
                throw new WrongCode(true);
            }
            reserve(fake.account, ip, now);
            fake.sent = now;
            decoys.putLast(id, fake);
        }
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "OTP_INVALID", "Mã OTP không hợp lệ.");
    }

    private static ApiException expired() {
        return new ApiException(HttpStatus.BAD_REQUEST, "OTP_EXPIRED", "Mã OTP đã hết hạn.");
    }

    static final class WrongCode extends ApiException {
        WrongCode(boolean locked) {
            super(locked ? HttpStatus.TOO_MANY_REQUESTS : HttpStatus.BAD_REQUEST,
                    locked ? "OTP_ATTEMPTS_EXCEEDED" : "OTP_INVALID",
                    locked ? "Đã vượt quá số lần nhập OTP." : "Mã OTP không hợp lệ.");
        }
    }
}
