package com.example.chatapp.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

public final class OtpDto {

    private static final String UUID_PATTERN =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
    private static final String CHALLENGE_REQUIRED =
            "Mã xác thực challengeId không được để trống.";
    private static final String CHALLENGE_INVALID =
            "ChallengeId không đúng định dạng UUID.";

    private OtpDto() {
    }

    public record VerifyOtpRequest(
            @NotBlank(message = CHALLENGE_REQUIRED)
            @Pattern(regexp = UUID_PATTERN, message = CHALLENGE_INVALID)
            String challengeId,

            @NotBlank(message = "Mã OTP không được để trống.")
            @Pattern(regexp = "[0-9]{6}", message = "Mã OTP phải gồm đúng 6 chữ số.")
            String code
    ) {
        @Override
        public String toString() {
            return "VerifyOtpRequest[REDACTED]";
        }
    }

    // REGISTER trả HTTP 200 không kèm token. Chỉ RESET_PASSWORD dùng DTO này.
    public record PasswordResetOtpResponse(String resetToken) {
        public PasswordResetOtpResponse {
            if (resetToken == null || resetToken.isBlank()) {
                throw new IllegalArgumentException("Reset token không được để trống.");
            }
        }

        @Override
        public String toString() {
            return "PasswordResetOtpResponse[REDACTED]";
        }
    }

    public record ResendOtpRequest(
            @NotBlank(message = CHALLENGE_REQUIRED)
            @Pattern(regexp = UUID_PATTERN, message = CHALLENGE_INVALID)
            String challengeId
    ) {
        @Override
        public String toString() {
            return "ResendOtpRequest[REDACTED]";
        }
    }
}
