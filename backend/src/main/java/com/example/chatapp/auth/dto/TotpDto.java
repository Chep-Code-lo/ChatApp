package com.example.chatapp.auth.dto;

import jakarta.validation.constraints.NotBlank;

public final class TotpDto {

    private TotpDto() {
    }

    public record TotpStatusResponse(boolean enabled) {
    }

    public record SetupTotpRequest(
            @NotBlank(message = "Mật khẩu hiện tại không được để trống.")
            String currentPassword
    ) {
        @Override
        public String toString() {
            return "SetupTotpRequest[REDACTED]";
        }
    }

    public record SetupTotpResponse(
            String secret,
            String otpauthUri,
            String issuer,
            String accountName
    ) {
        @Override
        public String toString() {
            return "SetupTotpResponse[REDACTED]";
        }
    }

    public record EnableTotpRequest(
            @NotBlank(message = "Mã xác thực không được để trống.")
            String code
    ) {
        @Override
        public String toString() {
            return "EnableTotpRequest[REDACTED]";
        }
    }

    public record DisableTotpRequest(
            @NotBlank(message = "Mật khẩu hiện tại không được để trống.")
            String currentPassword,

            @NotBlank(message = "Mã xác thực không được để trống.")
            String code
    ) {
        @Override
        public String toString() {
            return "DisableTotpRequest[REDACTED]";
        }
    }
}
