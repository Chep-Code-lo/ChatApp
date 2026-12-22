package com.example.chatapp.user.service;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import tools.jackson.databind.json.JsonMapper;

import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.user.dto.SettingsDto.SettingsResponse;
import com.example.chatapp.user.dto.SettingsDto.UpdateSettingsRequest;
import com.example.chatapp.user.entity.Theme;
import com.example.chatapp.user.entity.UserSettings;
import com.example.chatapp.user.repository.LanguageRepository;
import com.example.chatapp.user.repository.UserSettingsRepository;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class UserSettingsServiceTest {
    private final UserSettingsRepository settings = mock(UserSettingsRepository.class);
    private final LanguageRepository languages = mock(LanguageRepository.class);
    private final UserSettingsService service = new UserSettingsService(settings, languages);
    private final CurrentUser owner = new CurrentUser(7L, UUID.randomUUID());
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private UpdateSettingsRequest request(String json) {
        return JSON.readValue(json, UpdateSettingsRequest.class);
    }

    @Test
    void readsOwnerDefaults() {
        when(settings.findById(7L)).thenReturn(Optional.of(new UserSettings(7L)));
        assertEquals(new SettingsResponse("vi", "vi", Theme.SYSTEM), service.get(owner));
        verifyNoInteractions(languages);
    }

    @Test
    void themeOnlyReturnsStoredValuesWithoutLanguageLookup() {
        UserSettings row = mock(UserSettings.class);
        when(row.getAppLanguage()).thenReturn("vi");
        when(row.getTranslationLanguage()).thenReturn("en");
        when(row.getTheme()).thenReturn(Theme.DARK);
        when(settings.findById(7L)).thenReturn(Optional.of(row));
        assertEquals(new SettingsResponse("vi", "en", Theme.DARK),
                service.update(owner, request("{\"theme\":\"DARK\"}")));
        verify(settings).updateSettings(7L, null, null, Theme.DARK);
        verifyNoInteractions(languages);
    }

    @Test
    void identicalLanguagesAreCheckedOnceAndUnchangedValuesSucceed() {
        when(languages.findExistingCodes(Set.of("vi"))).thenReturn(Set.of("vi"));
        when(settings.findById(7L)).thenReturn(Optional.of(new UserSettings(7L)));
        assertEquals(new SettingsResponse("vi", "vi", Theme.SYSTEM), service.update(owner, request("""
                {"appLanguage":"vi","translationLanguage":"vi"}
                """)));
        verify(languages).findExistingCodes(Set.of("vi"));
        verify(settings).updateSettings(7L, "vi", "vi", null);
    }

    @Test
    void unsupportedTranslationRejectsWholePatch() {
        when(languages.findExistingCodes(Set.of("vi", "xx"))).thenReturn(Set.of("vi"));
        ApiException error = assertThrows(ApiException.class, () -> service.update(owner, request("""
                {"appLanguage":"vi","translationLanguage":"xx","theme":"LIGHT"}
                """)));
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatus());
        assertEquals("VALIDATION_ERROR", error.getCode());
        verify(languages).findExistingCodes(Set.of("vi", "xx"));
        verifyNoInteractions(settings);
    }

    @Test
    void emptyPatchDoesNotQueryDatabase() {
        ApiException error = assertThrows(ApiException.class, () -> service.update(owner, request("{}")));
        assertEquals("VALIDATION_ERROR", error.getCode());
        verifyNoInteractions(settings, languages);
    }

    @Test
    void missingSettingsAreNotSilentlyCreated() {
        ApiException error = assertThrows(ApiException.class,
                () -> service.update(owner, request("{\"theme\":\"SYSTEM\"}")));
        assertEquals(HttpStatus.NOT_FOUND, error.getStatus());
        verify(settings).updateSettings(7L, null, null, Theme.SYSTEM);
        verify(settings).findById(7L);
        verifyNoMoreInteractions(settings);
    }
}
