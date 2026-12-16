package com.example.chatapp.user.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonProperty;

public final class DeviceDto {

    private static final String VISIBLE_ASCII = "[!-~]+";

    private DeviceDto() {
    }

    public record RegisterDeviceRequest(
            @NotBlank
            @Size(max = 20)
            @Pattern(regexp = VISIBLE_ASCII)
            String platform,

            @NotBlank
            @Size(max = 512)
            @Pattern(regexp = VISIBLE_ASCII)
            @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
            String fcmToken
    ) {
        @JsonAnySetter
        public void rejectUnknownField(String key, Object value) {
            throw new IllegalArgumentException("Trường đăng ký thiết bị không hợp lệ.");
        }

        @Override
        public String toString() {
            return "RegisterDeviceRequest[REDACTED]";
        }
    }
}
