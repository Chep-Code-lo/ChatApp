package com.example.chatapp.user.controller;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.example.chatapp.auth.service.AuthService;
import com.example.chatapp.auth.service.PasswordService;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.exception.GlobalExceptionHandler;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.user.dto.DeviceDto.RegisterDeviceRequest;
import com.example.chatapp.user.dto.SettingsDto.SettingsResponse;
import com.example.chatapp.user.dto.UserDto.MyProfile;
import com.example.chatapp.user.dto.UserDto.PublicProfile;
import com.example.chatapp.user.entity.Theme;
import com.example.chatapp.user.service.UserDeviceService;
import com.example.chatapp.user.service.UserService;
import com.example.chatapp.user.service.UserSettingsService;

class UserControllerTest {
    private static final String ROOT = "/api/v1/users";
    private static final String ME = ROOT + "/me";
    private static final MediaType JSON = MediaType.APPLICATION_JSON;
    private final CurrentUser owner = new CurrentUser(7L, UUID.randomUUID());
    private final UserService users = mock(UserService.class);
    private final PasswordService passwords = mock(PasswordService.class);
    private final UserSettingsService settings = mock(UserSettingsService.class);
    private final UserDeviceService devices = mock(UserDeviceService.class);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated(owner, null, List.of()));
        mvc = MockMvcBuilders.standaloneSetup(new UserController(users, passwords, settings, devices))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void privateProfileUsesPrincipal() throws Exception {
        when(users.me(owner)).thenReturn(new MyProfile("7", "An", null, null, "+84912345678", null, null));
        mvc.perform(get(ME)).andExpect(status().isOk()).andExpect(jsonPath("$.phoneNumber").value("+84912345678"));
    }

    @Test
    void publicProfileExcludesContactDetails() throws Exception {
        when(users.publicProfile(owner, 8)).thenReturn(new PublicProfile("8", "Lan", null, null, "23", true, false, true));
        mvc.perform(get(ROOT + "/8")).andExpect(status().isOk())
                .andExpect(jsonPath("$.userId").value("8"))
                .andExpect(jsonPath("$.phoneNumber").doesNotHaveJsonPath())
                .andExpect(jsonPath("$.email").doesNotHaveJsonPath());
    }

    @Test
    void coverAndBlockAreBoundToAuthenticatedOwner() throws Exception {
        mvc.perform(put(ME + "/cover").contentType(JSON).content("{\"fileId\":\"77\"}"))
                .andExpect(status().isNoContent());
        mvc.perform(delete(ME + "/cover")).andExpect(status().isNoContent());
        mvc.perform(put(ME + "/blocks/9")).andExpect(status().isNoContent());
        mvc.perform(delete(ME + "/blocks/9")).andExpect(status().isNoContent());
        verify(users).changeCover(owner, "77");
        verify(users).changeCover(owner, null);
        verify(users).changeBlock(owner, 9, true);
        verify(users).changeBlock(owner, 9, false);
    }

    @Test
    void leavesSearchRouteToOtherController() throws Exception {
        mvc.perform(get(ROOT + "/search")).andExpect(status().isNotFound());
        verifyNoInteractions(users);
    }

    @Test
    void patchCanExplicitlyClearBio() throws Exception {
        when(users.update(eq(owner), any())).thenReturn(new MyProfile("7", "An", null, null, null, null, null));
        mvc.perform(patch(ME).contentType(JSON).content("{\"bio\":null}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.displayName").value("An"));
        verify(users).update(eq(owner), argThat(body -> body.hasBio() && body.bio() == null));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{}", "{\"phoneNumber\":\"123\"}", "{\"displayName\":\" \"}"})
    void rejectsInvalidProfileChanges(String json) throws Exception {
        mvc.perform(patch(ME).contentType(JSON).content(json)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(users);
    }

    @Test
    void avatarUsesUploadedFileId() throws Exception {
        mvc.perform(put(ME + "/avatar").contentType(JSON).content("{\"fileId\":\"42\"}"))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
        mvc.perform(delete(ME + "/avatar")).andExpect(status().isNoContent());
        verify(users).setAvatar(owner, "42");
        verify(users).removeAvatar(owner);
    }

    @Test
    void passwordChangeReturnsNoContent() throws Exception {
        mvc.perform(put(ME + "/password").contentType(JSON).content("""
                {"currentPassword":"OldPassword1","newPassword":"NewPassword2"}
                """)).andExpect(status().isNoContent());
        verify(passwords).change(owner, "OldPassword1", "NewPassword2");
    }

    @Test
    void returnsRetryAfterForPasswordLimit() throws Exception {
        doThrow(new AuthService.RateLimited(73)).when(passwords).change(owner, "wrong", "NewPassword2");
        mvc.perform(put(ME + "/password").contentType(JSON).content("""
                {"currentPassword":"wrong","newPassword":"NewPassword2"}
                """)).andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "73"))
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));
    }

    @Test
    void incorrectPasswordDoesNotTriggerTokenRefresh() throws Exception {
        doThrow(new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CURRENT_PASSWORD", "Invalid"))
                .when(passwords).change(owner, "wrong", "NewPassword2");
        mvc.perform(put(ME + "/password").contentType(JSON).content("""
                {"currentPassword":"wrong","newPassword":"NewPassword2"}
                """)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_CURRENT_PASSWORD"));
    }

    @Test
    void deleteAccountReturnsNoContent() throws Exception {
        mvc.perform(delete(ME).contentType(JSON).content("{\"currentPassword\":\"OldPassword1\"}"))
                .andExpect(status().isNoContent()).andExpect(content().string(""));
        verify(passwords).deactivate(owner, "OldPassword1");
    }

    @Test
    void deleteAccountRejectsBlankOrWrongPassword() throws Exception {
        mvc.perform(delete(ME).contentType(JSON).content("{\"currentPassword\":\" \"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(passwords);

        doThrow(new ApiException(HttpStatus.BAD_REQUEST, "INVALID_CURRENT_PASSWORD", "Invalid"))
                .when(passwords).deactivate(owner, "wrong");
        mvc.perform(delete(ME).contentType(JSON).content("{\"currentPassword\":\"wrong\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("INVALID_CURRENT_PASSWORD"));
    }

    @Test
    void deleteAccountReturnsRetryAfterWhenRateLimited() throws Exception {
        doThrow(new AuthService.RateLimited(55)).when(passwords).deactivate(owner, "wrong");
        mvc.perform(delete(ME).contentType(JSON).content("{\"currentPassword\":\"wrong\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "55"))
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));
    }

    @Test
    void readsAndUpdatesSettings() throws Exception {
        when(settings.get(owner)).thenReturn(new SettingsResponse("vi", "en", Theme.SYSTEM));
        when(settings.update(eq(owner), any())).thenReturn(new SettingsResponse("vi", "en", Theme.DARK));
        mvc.perform(get(ME + "/settings")).andExpect(status().isOk())
                .andExpect(jsonPath("$.theme").value("SYSTEM"));
        mvc.perform(patch(ME + "/settings").contentType(JSON).content("{\"theme\":\"DARK\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.theme").value("DARK"));
        verify(settings).update(eq(owner), argThat(body -> body.theme() == Theme.DARK));
    }

    @Test
    void deviceRoutesUseCurrentSession() throws Exception {
        UUID id = UUID.randomUUID();
        String path = ME + "/devices/" + id;
        mvc.perform(put(path).contentType(JSON).content("""
                {"platform":"ANDROID","fcmToken":"test-token"}
                """)).andExpect(status().isNoContent()).andExpect(content().string(""));
        mvc.perform(delete(path)).andExpect(status().isNoContent());
        verify(devices).register(owner, id, new RegisterDeviceRequest("ANDROID", "test-token"));
        verify(devices).unregister(owner, id);
    }

    @ParameterizedTest
    @ValueSource(strings = {"1-1-1-1-1", "invalid"})
    void rejectsInvalidDeviceId(String id) throws Exception {
        mvc.perform(delete(ME + "/devices/" + id)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(devices);
    }
}
