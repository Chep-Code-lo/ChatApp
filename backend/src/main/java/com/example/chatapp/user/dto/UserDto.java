package com.example.chatapp.user.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;

import org.hibernate.validator.constraints.CodePointLength;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;

public final class UserDto {

    private UserDto() {
    }

    public record MyProfile(
            String userId,
            String displayName,
            String bio,
            String avatarFileId,
            String phoneNumber,
            String email,
            String coverFileId
    ) {
        @Override
        public String toString() {
            return "MyProfile[REDACTED]";
        }
    }

    public record PublicProfile(String userId, String displayName, String bio, String avatarFileId,
                                String coverFileId, boolean friend, boolean blockedByMe, boolean canContact) {
    }

    public static final class UpdateProfileRequest {
        @CodePointLength(min = 1, max = 100)
        private String displayName;

        @CodePointLength(max = 200)
        private String bio;

        private boolean bioPresent;

        @JsonSetter(value = "displayName", nulls = Nulls.FAIL)
        public void setDisplayName(String value) {
            displayName = value;
        }

        // Omitting bio keeps the current value. Explicit null clears it.
        @JsonSetter("bio")
        public void setBio(String value) {
            bioPresent = true;
            bio = value;
        }

        @JsonAnySetter
        public void rejectUnknownField(String key, Object value) {
            throw new IllegalArgumentException("Trường cập nhật hồ sơ không hợp lệ.");
        }

        @JsonIgnore
        @AssertTrue(message = "Tên hiển thị không được để trống.")
        public boolean isDisplayNameValid() {
            return displayName == null || !displayName.isBlank();
        }

        @JsonIgnore
        @AssertTrue(message = "Cần cung cấp tên hiển thị hoặc tiểu sử.")
        public boolean isUpdatePresent() {
            return displayName != null || bioPresent;
        }

        public String displayName() {
            return displayName;
        }

        public boolean hasBio() {
            return bioPresent;
        }

        public String bio() {
            return bio;
        }
    }

    public record UpdateAvatarRequest(
            @NotBlank(message = "Mã tệp ảnh đại diện không được để trống.")
            String fileId
    ) {
    }

    public record ChangePasswordRequest(
            @NotBlank(message = "Mật khẩu hiện tại không được để trống.")
            String currentPassword,

            @NotBlank(message = "Mật khẩu mới không được để trống.")
            String newPassword
    ) {
        @Override
        public String toString() {
            return "ChangePasswordRequest[REDACTED]";
        }
    }

    public record DeleteAccountRequest(
            @NotBlank(message = "Mật khẩu hiện tại không được để trống.")
            String currentPassword
    ) {
        @Override
        public String toString() {
            return "DeleteAccountRequest[REDACTED]";
        }
    }
}
