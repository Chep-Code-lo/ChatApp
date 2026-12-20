package com.example.chatapp.auth.dto;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

import com.example.chatapp.auth.entity.OtpPurpose;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public final class AuthDto {

    private AuthDto() {
    }

    public record RegisterRequest(
            @NotBlank(message = "Số điện thoại không được để trống.")
            String phoneNumber,

            @NotBlank(message = "Mật khẩu không được để trống.")
            String password,

            @NotBlank(message = "Tên hiển thị không được để trống.")
            @Size(max = 50, message = "Tên hiển thị không được vượt quá 50 ký tự.")
            String displayName,

            @NotBlank(message = "Email không được để trống.")
            @Email(message = "Email không đúng định dạng.")
            @Size(max = 254, message = "Email không được vượt quá 254 ký tự.")
            String email
    ) {
        @Override
        public String toString() {
            return "RegisterRequest[REDACTED]";
        }
    }

    public record RegisterResponse(
            UUID challengeId,
            OtpPurpose purpose,
            Instant expiresAt,
            int resendAfterSeconds
    ) {
        public RegisterResponse {
            Objects.requireNonNull(challengeId, "challengeId");
            Objects.requireNonNull(expiresAt, "expiresAt");
            if (purpose != OtpPurpose.REGISTER || resendAfterSeconds < 0) {
                throw new IllegalArgumentException("Thông tin xác minh đăng ký không hợp lệ.");
            }
        }

        public static RegisterResponse of(UUID challengeId, Instant expiresAt, int resendAfterSeconds) {
            return new RegisterResponse(challengeId, OtpPurpose.REGISTER, expiresAt, resendAfterSeconds);
        }
    }

    public record LoginRequest(
            @NotBlank(message = "Số điện thoại không được để trống.")
            String phoneNumber,

            @NotBlank(message = "Mật khẩu không được để trống.")
            String password,

            String totpCode
    ) {
        public LoginRequest(String phoneNumber, String password) {
            this(phoneNumber, password, null);
        }

        @Override
        public String toString() {
            return "LoginRequest[REDACTED]";
        }
    }

    public record LoginProfile(String userId, String displayName, String avatarFileId) {
    }

    public record LoginResponse(String accessToken, String refreshToken, LoginProfile user) {
        @Override
        public String toString() {
            return "LoginResponse[REDACTED]";
        }
    }

    public record RefreshTokenRequest(
            @NotBlank(message = "Refresh token không được để trống.")
            String refreshToken
    ) {
        @Override
        public String toString() {
            return "RefreshTokenRequest[REDACTED]";
        }
    }

    public record RefreshTokenResponse(
            String accessToken,
            String refreshToken,
            Instant accessTokenExpiresAt,
            Instant refreshTokenExpiresAt
    ) {
        @Override
        public String toString() {
            return "RefreshTokenResponse[REDACTED]";
        }
    }
}
