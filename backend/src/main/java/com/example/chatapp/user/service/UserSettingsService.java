package com.example.chatapp.user.service;

import java.util.HashSet;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.user.dto.SettingsDto.SettingsResponse;
import com.example.chatapp.user.dto.SettingsDto.UpdateSettingsRequest;
import com.example.chatapp.user.entity.UserSettings;
import com.example.chatapp.user.repository.LanguageRepository;
import com.example.chatapp.user.repository.UserSettingsRepository;

@Service
public class UserSettingsService {
    private final UserSettingsRepository settings;
    private final LanguageRepository languages;

    public UserSettingsService(UserSettingsRepository settings, LanguageRepository languages) {
        this.settings = settings;
        this.languages = languages;
    }

    @Transactional(readOnly = true)
    public SettingsResponse get(CurrentUser owner) {
        UserSettings row = settings.findById(owner.userId()).orElseThrow(() ->
                new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy cài đặt."));
        return new SettingsResponse(row.getAppLanguage(), row.getTranslationLanguage(), row.getTheme());
    }

    @Transactional
    public SettingsResponse update(CurrentUser owner, UpdateSettingsRequest request) {
        if (!request.isUpdatePresent()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                    "Cần cung cấp ít nhất một cài đặt.");
        }
        Set<String> codes = new HashSet<>();
        if (request.appLanguage() != null) {
            codes.add(request.appLanguage());
        }
        if (request.translationLanguage() != null) {
            codes.add(request.translationLanguage());
        }
        if (!codes.isEmpty() && !languages.findExistingCodes(codes).containsAll(codes)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                    "Ngôn ngữ không được hỗ trợ.");
        }

        settings.updateSettings(owner.userId(), request.appLanguage(),
                request.translationLanguage(), request.theme());
        // A no-op update can report zero changed rows. Read back to distinguish a missing row.
        return get(owner);
    }
}
