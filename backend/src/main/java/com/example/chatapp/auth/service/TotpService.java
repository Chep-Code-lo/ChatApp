package com.example.chatapp.auth.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.OptionalLong;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.chatapp.auth.dto.TotpDto.SetupTotpResponse;
import com.example.chatapp.auth.dto.TotpDto.TotpStatusResponse;
import com.example.chatapp.auth.entity.UserTotp;
import com.example.chatapp.auth.repository.UserTotpRepository;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.user.entity.UserStatus;
import com.example.chatapp.user.repository.UserRepository;

@Service
public class TotpService {
    private static final String ISSUER = "QALL";
    private static final String CIPHER = "AES/GCM/NoPadding";
    private static final int IV_LENGTH = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserTotpRepository totpRepo;
    private final UserRepository users;
    private final PasswordService passwords;
    private final SessionService sessions;
    private final TransactionTemplate transaction;
    private final SecretKeySpec aesKey;
    private final AuthService.Window verifyFailures = new AuthService.Window(5, 15 * 60);

    public TotpService(
            UserTotpRepository totpRepo,
            UserRepository users,
            PasswordService passwords,
            SessionService sessions,
            PlatformTransactionManager manager,
            @Value("${TOTP_ENCRYPTION_KEY:${SESSION_JWT_KEY:}}") String encodedKey) {
        this.totpRepo = totpRepo;
        this.users = users;
        this.passwords = passwords;
        this.sessions = sessions;
        this.transaction = new TransactionTemplate(manager);
        this.aesKey = deriveKey(encodedKey);
    }

    @Transactional(readOnly = true)
    public TotpStatusResponse status(CurrentUser owner) {
        boolean enabled = totpRepo.findById(owner.userId()).map(UserTotp::isEnabled).orElse(false);
        return new TotpStatusResponse(enabled);
    }

    public SetupTotpResponse setup(CurrentUser owner, String currentPassword) {
        requireKey();
        String previousHash = passwords.verifyCurrentPassword(owner, currentPassword);
        String secret = TotpCode.generateSecret();
        String encrypted = encrypt(secret);
        return transaction.execute(status -> {
            var user = users.findWithLockById(owner.userId())
                    .filter(u -> u.getStatus() == UserStatus.ACTIVE)
                    .orElseThrow(TotpService::unauthorized);
            if (!previousHash.equals(user.getPasswordHash())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CURRENT_PASSWORD",
                        "Mật khẩu hiện tại không chính xác.");
            }
            var existing = totpRepo.findWithLockByUserId(owner.userId()).orElse(null);
            if (existing != null && existing.isEnabled()) {
                throw new ApiException(HttpStatus.CONFLICT, "CONFLICT", "Xác thực 2 bước đã được bật.");
            }
            if (existing == null) {
                totpRepo.save(new UserTotp(owner.userId(), encrypted));
            } else {
                existing.replacePendingSecret(encrypted);
            }
            String account = user.getPhoneNumber();
            return new SetupTotpResponse(secret, TotpCode.otpauthUri(ISSUER, account, secret), ISSUER, account);
        });
    }

    public void enable(CurrentUser owner, String code) {
        requireKey();
        String key = owner.userId().toString();
        verifyFailures.check(key, Instant.now().getEpochSecond());
        transaction.executeWithoutResult(status -> {
            users.findWithLockById(owner.userId())
                    .filter(u -> u.getStatus() == UserStatus.ACTIVE)
                    .orElseThrow(TotpService::unauthorized);
            var record = totpRepo.findWithLockByUserId(owner.userId())
                    .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                            "Chưa khởi tạo thiết lập xác thực 2 bước."));
            if (record.isEnabled()) {
                throw new ApiException(HttpStatus.CONFLICT, "CONFLICT", "Xác thực 2 bước đã được bật.");
            }
            String secret = decrypt(record.getSecretEncrypted());
            OptionalLong step = TotpCode.verifyStep(secret, clean(code), Instant.now().getEpochSecond(), null);
            if (step.isEmpty()) {
                verifyFailures.take(key, Instant.now().getEpochSecond());
                throw invalidCode(HttpStatus.BAD_REQUEST);
            }
            record.enable(step.getAsLong());
            sessions.revokeOthers(owner);
        });
        verifyFailures.clear(key);
    }

    public void disable(CurrentUser owner, String currentPassword, String code) {
        requireKey();
        String key = owner.userId().toString();
        verifyFailures.check(key, Instant.now().getEpochSecond());
        String previousHash = passwords.verifyCurrentPassword(owner, currentPassword);
        transaction.executeWithoutResult(status -> {
            var user = users.findWithLockById(owner.userId())
                    .filter(u -> u.getStatus() == UserStatus.ACTIVE)
                    .orElseThrow(TotpService::unauthorized);
            if (!previousHash.equals(user.getPasswordHash())) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CURRENT_PASSWORD",
                        "Mật khẩu hiện tại không chính xác.");
            }
            var record = totpRepo.findWithLockByUserId(owner.userId())
                    .filter(UserTotp::isEnabled)
                    .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                            "Xác thực 2 bước hiện chưa được bật."));
            String secret = decrypt(record.getSecretEncrypted());
            OptionalLong step = TotpCode.verifyStep(secret, clean(code),
                    Instant.now().getEpochSecond(), record.getLastUsedStep());
            if (step.isEmpty()) {
                verifyFailures.take(key, Instant.now().getEpochSecond());
                throw invalidCode(HttpStatus.BAD_REQUEST);
            }
            totpRepo.delete(record);
        });
        verifyFailures.clear(key);
    }

    /** Called inside AuthService.login's active transaction after password verification. */
    void verifyForLoginLocked(long userId, String totpCode) {
        var record = totpRepo.findWithLockByUserId(userId).orElse(null);
        if (record == null || !record.isEnabled()) {
            return;
        }
        requireKey();
        String candidate = clean(totpCode);
        if (candidate.isEmpty()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "TWO_FACTOR_REQUIRED",
                    "Vui lòng nhập mã xác thực 2 bước (6 chữ số).");
        }
        String secret = decrypt(record.getSecretEncrypted());
        OptionalLong step = TotpCode.verifyStep(secret, candidate,
                Instant.now().getEpochSecond(), record.getLastUsedStep());
        if (step.isEmpty()) {
            throw invalidCode(HttpStatus.UNAUTHORIZED);
        }
        record.markUsed(step.getAsLong());
    }

    private String encrypt(String plainSecret) {
        try {
            byte[] iv = new byte[IV_LENGTH];
            RANDOM.nextBytes(iv);
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.ENCRYPT_MODE, aesKey, new GCMParameterSpec(TAG_BITS, iv));
            byte[] encrypted = cipher.doFinal(plainSecret.getBytes(StandardCharsets.UTF_8));
            byte[] payload = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, payload, 0, iv.length);
            System.arraycopy(encrypted, 0, payload, iv.length, encrypted.length);
            return Base64.getEncoder().encodeToString(payload);
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("Cannot encrypt TOTP secret", ex);
        }
    }

    private String decrypt(String stored) {
        try {
            byte[] payload = Base64.getDecoder().decode(stored);
            if (payload.length <= IV_LENGTH) {
                throw new IllegalStateException("Corrupt TOTP payload");
            }
            Cipher cipher = Cipher.getInstance(CIPHER);
            cipher.init(Cipher.DECRYPT_MODE, aesKey, new GCMParameterSpec(TAG_BITS, payload, 0, IV_LENGTH));
            byte[] plain = cipher.doFinal(payload, IV_LENGTH, payload.length - IV_LENGTH);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | IllegalArgumentException ex) {
            throw new IllegalStateException("Cannot decrypt TOTP secret", ex);
        }
    }

    private void requireKey() {
        if (aesKey == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
                    "Dịch vụ xác thực 2 bước tạm thời không khả dụng.");
        }
    }

    private static SecretKeySpec deriveKey(String encodedKey) {
        if (encodedKey == null || encodedKey.isBlank()) {
            return null;
        }
        byte[] raw = Base64.getDecoder().decode(encodedKey);
        if (raw.length < 32) {
            throw new IllegalArgumentException("TOTP_ENCRYPTION_KEY cần ít nhất 32 byte.");
        }
        try {
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            sha.update("QALL-TOTP-AES256:".getBytes(StandardCharsets.UTF_8));
            sha.update(raw);
            return new SecretKeySpec(sha.digest(), "AES");
        } catch (GeneralSecurityException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    private static String clean(String value) {
        return value == null ? "" : value.replace(" ", "").trim();
    }

    private static ApiException invalidCode(HttpStatus status) {
        return new ApiException(status, "INVALID_TOTP_CODE",
                "Mã xác thực 2 bước không chính xác hoặc đã hết hạn.");
    }

    private static ApiException unauthorized() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Vui lòng đăng nhập lại.");
    }
}
