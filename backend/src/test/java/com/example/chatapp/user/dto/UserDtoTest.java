package com.example.chatapp.user.dto;

import static org.junit.jupiter.api.Assertions.*;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

class UserDtoTest {
    private static final ValidatorFactory FACTORY = Validation.buildDefaultValidatorFactory();
    private static final Validator VALIDATOR = FACTORY.getValidator();
    private final JsonMapper mapper = JsonMapper.builder().build();

    @AfterAll
    static void closeFactory() {
        FACTORY.close();
    }

    private UserDto.UpdateProfileRequest patch(String json) {
        return mapper.readValue(json, UserDto.UpdateProfileRequest.class);
    }

    @Test
    void publicProfileExposesOnlyPublicFields() {
        var profile = new UserDto.PublicProfile("1", "An", "Bio", "file-123", "44", true, false, true);
        var json = mapper.readTree(mapper.writeValueAsString(profile));
        assertEquals(8, json.size());
        assertEquals("44", json.get("coverFileId").asString());
        assertTrue(json.get("friend").asBoolean());
        assertFalse(json.get("blockedByMe").asBoolean());
        assertTrue(json.get("canContact").asBoolean());
        assertEquals("1", json.get("userId").asString());
        assertEquals("An", json.get("displayName").asString());
        assertEquals("Bio", json.get("bio").asString());
        assertEquals("file-123", json.get("avatarFileId").asString());
    }

    @Test
    void privateProfileHasContactsWithoutSecrets() {
        var me = new UserDto.MyProfile("1", "An", null, null, "+84901234567", "an@example.com", null);
        var json = mapper.readTree(mapper.writeValueAsString(me));
        assertEquals(me.phoneNumber(), json.get("phoneNumber").asString());
        assertEquals(me.email(), json.get("email").asString());
        assertFalse(json.has("passwordHash"));
        assertFalse(json.has("status"));
        assertEquals("MyProfile[REDACTED]", me.toString());
    }

    @Test
    void distinguishesOmittedAndClearedBio() {
        var name = patch("""
                {"displayName":"An"}
                """);
        assertTrue(VALIDATOR.validate(name).isEmpty());
        assertFalse(name.hasBio());
        assertEquals("An", name.displayName());
        var clear = patch("""
                {"bio":null}
                """);
        assertTrue(VALIDATOR.validate(clear).isEmpty());
        assertTrue(clear.hasBio());
        assertNull(clear.bio());
        assertNull(clear.displayName());
    }

    @Test
    void limitsCountUnicodeCodePoints() {
        var update = new UserDto.UpdateProfileRequest();
        update.setDisplayName("🌱".repeat(100));
        update.setBio("🌱".repeat(200));
        assertTrue(VALIDATOR.validate(update).isEmpty());
        update.setDisplayName("a".repeat(101));
        update.setBio("b".repeat(201));
        assertEquals(2, VALIDATOR.validate(update).size());
    }

    @Test
    void emptyPatchBlankNameAndNullNameAreRejected() {
        assertFalse(VALIDATOR.validate(patch("{}")).isEmpty());
        assertFalse(VALIDATOR.validate(patch("""
                {"displayName":"   ","bio":"An"}
                """)).isEmpty());
        assertThrows(JacksonException.class, () -> patch("""
                {"displayName":null}
                """));
    }

    @ParameterizedTest
    @ValueSource(strings = {"userId", "phoneNumber", "email", "password", "passwordHash", "avatarFileId", "status"})
    void cannotEditProtectedFieldsThroughPatch(String field) {
        assertThrows(JacksonException.class, () -> patch("""
                {"displayName":"An","%s":"value"}
                """.formatted(field)));
    }

    @Test
    void avatarUsesAnUploadedFileId() {
        var body = mapper.readValue("""
                {"fileId":"file-123"}
                """, UserDto.UpdateAvatarRequest.class);
        assertTrue(VALIDATOR.validate(body).isEmpty());
        assertEquals("file-123", body.fileId());
        assertFalse(VALIDATOR.validate(new UserDto.UpdateAvatarRequest(" ")).isEmpty());
    }

    @Test
    void passwordChangeNeedsBothFieldsAndRedactsLogs() {
        var body = mapper.readValue("""
                {"currentPassword":"OldPass1","newPassword":"NewPass2"}
                """, UserDto.ChangePasswordRequest.class);
        assertTrue(VALIDATOR.validate(body).isEmpty());
        assertEquals("ChangePasswordRequest[REDACTED]", body.toString());
        assertEquals(2, VALIDATOR.validate(new UserDto.ChangePasswordRequest(null, " ")).size());
    }
}
