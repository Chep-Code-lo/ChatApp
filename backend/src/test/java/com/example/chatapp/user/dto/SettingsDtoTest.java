package com.example.chatapp.user.dto;

import static org.junit.jupiter.api.Assertions.*;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

import com.example.chatapp.user.entity.Theme;
import com.example.chatapp.user.entity.UserSettings;
import com.example.chatapp.user.dto.SettingsDto.SettingsResponse;
import com.example.chatapp.user.dto.SettingsDto.UpdateSettingsRequest;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

class SettingsDtoTest {
    private static final ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();
    private static final Validator VALIDATOR = FACTORY.getValidator();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @AfterAll
    static void closeFactory() {
        FACTORY.close();
    }

    private UpdateSettingsRequest patch(String json) {
        return mapper.readValue(json, UpdateSettingsRequest.class);
    }

    @Test
    void responseContainsOnlyTheThreeSettings() {
        var settings = new UserSettings(1L);
        var response = new SettingsResponse(settings.getAppLanguage(),
                settings.getTranslationLanguage(), settings.getTheme());
        var json = mapper.readTree(mapper.writeValueAsString(response));
        assertEquals(3, json.size());
        assertEquals("vi", json.get("appLanguage").asString());
        assertEquals("vi", json.get("translationLanguage").asString());
        assertEquals("SYSTEM", json.get("theme").asString());
    }

    @ParameterizedTest
    @EnumSource(Theme.class)
    void themeOnlyLeavesLanguagesUntouched(Theme theme) {
        var request = patch("""
                {"theme":"%s"}
                """.formatted(theme.name()));
        assertTrue(VALIDATOR.validate(request).isEmpty());
        assertEquals(theme, request.theme());
        assertNull(request.appLanguage());
        assertNull(request.translationLanguage());
    }

    @Test
    void preservesCaseOfLanguageCodes() {
        var request = patch("""
                {"appLanguage":"zh-Hans","translationLanguage":"zh-Hant"}
                """);
        assertTrue(VALIDATOR.validate(request).isEmpty());
        assertEquals("zh-Hans", request.appLanguage());
        assertEquals("zh-Hant", request.translationLanguage());
        assertNull(request.theme());
    }

    @Test
    void acceptsAllFieldsTogether() {
        var request = patch("""
                {"appLanguage":"vi","translationLanguage":"en","theme":"DARK"}
                """);
        assertTrue(VALIDATOR.validate(request).isEmpty());
        assertEquals("vi", request.appLanguage());
        assertEquals("en", request.translationLanguage());
        assertEquals(Theme.DARK, request.theme());
    }

    @Test
    void rejectsEmptyPatch() {
        assertFalse(VALIDATOR.validate(patch("{}")).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " ", " vi", "zh_Hans", "zh--Hans", "vi-", "123", "Tiếng Việt"})
    void rejectsMalformedLanguages(String code) {
        var request = patch("""
                {"appLanguage":"%s","translationLanguage":"%s"}
                """.formatted(code, code));
        assertEquals(2, VALIDATOR.validate(request).size());
    }

    @Test
    void respectsColumnLengthBeforeCatalogLookup() {
        var request = patch("""
                {"appLanguage":"%s","translationLanguage":"%s"}
                """.formatted("a".repeat(35), "b".repeat(36)));
        var errors = VALIDATOR.validate(request);
        assertEquals(1, errors.size());
        assertEquals("translationLanguage", errors.iterator().next().getPropertyPath().toString());
    }

    @ParameterizedTest
    @ValueSource(strings = {"appLanguage", "translationLanguage", "theme"})
    void rejectsExplicitNull(String field) {
        assertThrows(JacksonException.class, () -> patch("""
                {"%s":null}
                """.formatted(field)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"0", "1", "\"dark\"", "\"AUTO\"", "\"\""})
    void rejectsUnknownOrNumericTheme(String value) {
        assertThrows(JacksonException.class, () -> patch("""
                {"theme":%s}
                """.formatted(value)));
    }

    @Test
    void cannotSelectAnotherAccount() {
        assertThrows(JacksonException.class, () -> patch("""
                {"theme":"LIGHT","userId":"2"}
                """));
    }
}
