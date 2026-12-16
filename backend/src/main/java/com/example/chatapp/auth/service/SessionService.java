package com.example.chatapp.auth.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HexFormat;
import java.util.UUID;

import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.CredentialsExpiredException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.chatapp.auth.dto.AuthDto.RefreshTokenResponse;
import com.example.chatapp.auth.entity.AuthSession;
import com.example.chatapp.auth.repository.AuthSessionRepository;
import com.example.chatapp.auth.repository.UserDeviceRepository;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.AccessTokenVerifier;
import com.example.chatapp.common.security.CurrentUser;
import com.nimbusds.jose.jwk.source.ImmutableSecret;

@Service
public class SessionService implements AccessTokenVerifier {
    private final AuthSessionRepository sessions;
    private final UserDeviceRepository devices;
    private final ApplicationEventPublisher events;
    private final JwtEncoder encoder;
    private final JwtDecoder decoder;

    // WebSocket consumers must handle this event AFTER_COMMIT.
    public record Revoked(long userId, UUID sessionId, UUID exceptSessionId) {
    }

    public SessionService(AuthSessionRepository sessions, UserDeviceRepository devices,
            ApplicationEventPublisher events, @Value("${SESSION_JWT_KEY:}") String encodedKey) {
        this.sessions = sessions;
        this.devices = devices;
        this.events = events;
        if (encodedKey.isBlank()) {
            encoder = null;
            decoder = null;
            return;
        }
        byte[] bytes = Base64.getDecoder().decode(encodedKey);
        if (bytes.length < 32) {
            throw new IllegalArgumentException("SESSION_JWT_KEY cần ít nhất 32 byte.");
        }
        var key = new SecretKeySpec(bytes, "HmacSHA256");
        encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        var verifier = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        verifier.setJwtValidator(jwt -> {
            Instant now = Instant.now();
            if (jwt.getExpiresAt() == null || (jwt.getNotBefore() != null && jwt.getNotBefore().isAfter(now))) {
                return OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
            }
            return jwt.getExpiresAt().isAfter(now) ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(new OAuth2Error("token_expired"));
        });
        decoder = verifier;
    }

    // Only called by the login flow after authentication.
    @Transactional
    public RefreshTokenResponse create(long userId) {
        requireKey();
        var now = utcNow();
        // Hibernate assigns the session UUID at persist time, before flush.
        var session = sessions.save(new AuthSession(userId, sha256(UUID.randomUUID().toString()),
                now, now.plusDays(30)));
        var pair = issue(session, now);
        session.initializeRefreshHash(sha256(pair.refreshToken()));
        return pair;
    }

    @Transactional(noRollbackFor = Replay.class)
    public RefreshTokenResponse refresh(String token) {
        requireKey();
        CurrentUser owner;
        try {
            owner = authenticate(token, "refresh");
        } catch (CredentialsExpiredException ex) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "TOKEN_EXPIRED", "Token đã hết hạn.");
        } catch (BadCredentialsException ex) {
            throw unauthorized();
        }
        var session = sessions.findWithLockById(owner.sessionId()).orElseThrow(SessionService::unauthorized);
        var now = utcNow();
        if (!session.getUserId().equals(owner.userId()) || !session.isActive(now)) {
            throw unauthorized();
        }
        // A valid signature binds even older generations to this session.
        if (!session.getRefreshTokenHash().equals(sha256(token))) {
            revoke(owner, now);
            throw new Replay();
        }
        var pair = issue(session, now);
        session.rotate(sha256(pair.refreshToken()), now);
        return pair;
    }

    @Override
    @Transactional(readOnly = true)
    public CurrentUser verify(String accessToken) {
        CurrentUser owner = authenticate(accessToken, "access");
        if (!sessions.existsByIdAndUserIdAndRevokedAtIsNullAndExpiresAtAfter(
                owner.sessionId(), owner.userId(), utcNow())) {
            throw badToken();
        }
        return owner;
    }

    @Transactional
    public void logout(String token) {
        requireKey();
        CurrentUser owner;
        try {
            owner = authenticate(token, "refresh");
        } catch (BadCredentialsException | CredentialsExpiredException ignored) {
            return;
        }
        revoke(owner, utcNow());
    }

    private void revoke(CurrentUser owner, LocalDateTime now) {
        if (sessions.revokeSession(owner.sessionId(), owner.userId(), now) == 1) {
            devices.deleteBySession(owner.sessionId(), owner.userId());
            events.publishEvent(new Revoked(owner.userId(), owner.sessionId(), null));
        }
    }

    @Transactional
    public void revokeAll(long userId) {
        sessions.revokeAllSessions(userId, utcNow());
        devices.deleteAllByUser(userId);
        events.publishEvent(new Revoked(userId, null, null));
    }

    @Transactional
    public void revokeOthers(CurrentUser owner) {
        sessions.revokeOtherSessions(owner.userId(), owner.sessionId(), utcNow());
        devices.deleteOtherSessionsByUser(owner.userId(), owner.sessionId());
        events.publishEvent(new Revoked(owner.userId(), null, owner.sessionId()));
    }

    private RefreshTokenResponse issue(AuthSession session, LocalDateTime time) {
        Instant now = time.toInstant(ZoneOffset.UTC);
        Instant end = session.getExpiresAt().toInstant(ZoneOffset.UTC);
        Instant accessEnd = now.plus(15, ChronoUnit.MINUTES);
        if (accessEnd.isAfter(end)) {
            accessEnd = end;
        }
        return new RefreshTokenResponse(sign(session, "access", now, accessEnd),
                sign(session, "refresh", now, end), accessEnd, end);
    }

    private String sign(AuthSession session, String kind, Instant now, Instant expiry) {
        var claims = JwtClaimsSet.builder().subject(session.getUserId().toString())
                .claim("sessionId", session.getId().toString()).claim("kind", kind)
                .id(UUID.randomUUID().toString()).issuedAt(now).expiresAt(expiry).build();
        var header = JwsHeader.with(MacAlgorithm.HS256).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    private CurrentUser authenticate(String token, String kind) {
        if (decoder == null || token == null || token.isBlank() || token.length() > 2048) {
            throw badToken();
        }
        try {
            String signature = token.substring(token.lastIndexOf('.') + 1);
            if (!Base64.getUrlEncoder().withoutPadding().encodeToString(
                    Base64.getUrlDecoder().decode(signature)).equals(signature)) {
                throw badToken();
            }
            Jwt jwt = decoder.decode(token);
            if (!kind.equals(jwt.getClaimAsString("kind"))
                    || jwt.getSubject() == null || jwt.getClaimAsString("sessionId") == null) {
                throw badToken();
            }
            return new CurrentUser(Long.valueOf(jwt.getSubject()),
                    UUID.fromString(jwt.getClaimAsString("sessionId")));
        } catch (JwtValidationException ex) {
            if (ex.getErrors().stream().anyMatch(error -> "token_expired".equals(error.getErrorCode()))) {
                throw new CredentialsExpiredException("Token đã hết hạn.");
            }
            throw badToken();
        } catch (JwtException | IllegalArgumentException ex) {
            throw badToken();
        }
    }

    private void requireKey() {
        if (encoder == null) {
            throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
                    "Dịch vụ phiên tạm thời không khả dụng.");
        }
    }

    private static LocalDateTime utcNow() {
        return LocalDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }

    private static BadCredentialsException badToken() {
        return new BadCredentialsException("Token không hợp lệ.");
    }

    private static ApiException unauthorized() {
        return new ApiException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Vui lòng đăng nhập lại.");
    }

    static final class Replay extends ApiException {
        Replay() {
            super(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Vui lòng đăng nhập lại.");
        }
    }
}
