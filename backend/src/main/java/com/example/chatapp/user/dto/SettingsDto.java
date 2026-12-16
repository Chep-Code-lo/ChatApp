package com.example.chatapp.user.dto;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import com.example.chatapp.user.entity.Theme;
import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;

public final class SettingsDto {

    private SettingsDto() {
    }

    public record SettingsResponse(String appLanguage, String translationLanguage, Theme theme) {
    }

    public static final class UpdateSettingsRequest {
        private static final String LANGUAGE_CODE = "[A-Za-z]++(?:-[A-Za-z0-9]++)*+";

        @JsonSetter(value = "appLanguage", nulls = Nulls.FAIL)
        @Size(max = 35)
        @Pattern(regexp = LANGUAGE_CODE)
        private String appLanguage;

        @JsonSetter(value = "translationLanguage", nulls = Nulls.FAIL)
        @Size(max = 35)
        @Pattern(regexp = LANGUAGE_CODE)
        private String translationLanguage;

        private Theme theme;

        // Accept enum names only, never numeric ordinals.
        @JsonSetter(value = "theme", nulls = Nulls.FAIL)
        public void setTheme(String value) {
            theme = Theme.valueOf(value);
        }

        @JsonAnySetter
        public void rejectUnknownField(String key, Object value) {
            throw new IllegalArgumentException("Trường cài đặt không hợp lệ.");
        }

        @AssertTrue(message = "Cần cung cấp ít nhất một cài đặt.")
        @JsonIgnore
        public boolean isUpdatePresent() {
            return appLanguage != null || translationLanguage != null || theme != null;
        }

        public String appLanguage() {
            return appLanguage;
        }

        public String translationLanguage() {
            return translationLanguage;
        }

        public Theme theme() {
            return theme;
        }
    }
}
