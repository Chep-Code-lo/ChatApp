package com.example.chatapp.user.dto;

import static org.junit.jupiter.api.Assertions.*;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import com.example.chatapp.user.dto.DeviceDto.RegisterDeviceRequest;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

class DeviceDtoTest {
    private static final ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();
    private static final Validator VALIDATOR = FACTORY.getValidator();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @AfterAll
    static void closeFactory() {
        FACTORY.close();
    }

    @Test
    void readsTokenVerbatimButNeverEchoesIt() {
        var body = mapper.readValue("""
                {"platform":"ANDROID","fcmToken":"abc:DEF-12_3.4"}
                """, RegisterDeviceRequest.class);
        assertTrue(VALIDATOR.validate(body).isEmpty());
        assertEquals("ANDROID", body.platform());
        assertEquals("abc:DEF-12_3.4", body.fcmToken());
        assertEquals("RegisterDeviceRequest[REDACTED]", body.toString());
        var json = mapper.readTree(mapper.writeValueAsString(body));
        assertFalse(json.has("fcmToken"));
        assertEquals("ANDROID", json.get("platform").asString());
    }

    @Test
    void acceptsColumnLimitsAndRejectsOverflow() {
        assertTrue(VALIDATOR.validate(new RegisterDeviceRequest("a".repeat(20), "t".repeat(512))).isEmpty());
        assertEquals(2, VALIDATOR.validate(new RegisterDeviceRequest("a".repeat(21), "t".repeat(513))).size());
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "a b", "token\n", "\tabc", "có-dấu", "🔥"})
    void rejectsInvalidPlatformOrToken(String value) {
        assertFalse(VALIDATOR.validate(new RegisterDeviceRequest(value, "abc")).isEmpty());
        assertFalse(VALIDATOR.validate(new RegisterDeviceRequest("ANDROID", value)).isEmpty());
    }

    @ParameterizedTest
    @ValueSource(strings = {"deviceId", "userId", "sessionId", "updatedAt"})
    void rejectsIdentityAndMetadataInBody(String key) {
        assertThrows(JacksonException.class, () -> mapper.readValue("""
                {"platform":"ANDROID","fcmToken":"abc","%s":"override"}
                """.formatted(key), RegisterDeviceRequest.class));
    }

    @Test
    void missingFieldsFailValidation() {
        var body = mapper.readValue("{}", RegisterDeviceRequest.class);
        assertFalse(VALIDATOR.validate(body).isEmpty());
    }
}
