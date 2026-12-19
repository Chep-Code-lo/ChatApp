package com.example.chatapp.auth.dto;

import java.util.Objects;
import java.util.UUID;

import com.example.chatapp.auth.entity.OtpPurpose;

import jakarta.validation.constraints.NotBlank;

public final class PasswordDto {

    private PasswordDto() {
    }

    public record ForgotPasswordRequest(
            @NotBlank(message = "Số điện thoại không được để trống.")
            String phoneNumber
    ) {
        @Override
        public String toString() {
            return "ForgotPasswordRequest[REDACTED]";
        }
    }

    public record ForgotPasswordResponse(UUID challengeId, OtpPurpose purpose) {
        public ForgotPasswordResponse {
            Objects.requireNonNull(challengeId, "challengeId");
            if (purpose != OtpPurpose.RESET_PASSWORD) {
                throw new IllegalArgumentException("Mục đích xác minh phải là RESET_PASSWORD.");
            }
        }

        public static ForgotPasswordResponse of(UUID challengeId) {
            return new ForgotPasswordResponse(challengeId, OtpPurpose.RESET_PASSWORD);
        }
    }

    public record ResetPasswordRequest(
            @NotBlank(message = "Reset token không được để trống.")
            String resetToken,

            @NotBlank(message = "Mật khẩu mới không được để trống.")
            String newPassword
    ) {
        @Override
        public String toString() {
            return "ResetPasswordRequest[REDACTED]";
        }
    }
}
