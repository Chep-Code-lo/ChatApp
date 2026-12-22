package com.example.chatapp.auth.controller;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import com.example.chatapp.auth.dto.AuthDto;
import com.example.chatapp.auth.dto.OtpDto;
import com.example.chatapp.auth.dto.PasswordDto;
import com.example.chatapp.auth.service.AuthService;
import com.example.chatapp.auth.service.OtpService;
import com.example.chatapp.auth.service.PasswordService;
import com.example.chatapp.auth.service.SessionService;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.exception.GlobalExceptionHandler;

class AuthControllerTest {
    private static final UUID ID = UUID.randomUUID();
    private static final String IP = "192.0.2.1";
    private static final String LOGIN = """
            {"phoneNumber":"0901234567","password":"Password1"}
            """;
    private static final String TOKEN = """
            {"refreshToken":"refresh"}
            """;
    private static final String VERIFY = """
            {"challengeId":"%s","code":"012345"}
            """.formatted(ID);
    private static final String RESEND = """
            {"challengeId":"%s"}
            """.formatted(ID);
    private final AuthService auth = mock(AuthService.class);
    private final OtpService otp = mock(OtpService.class);
    private final SessionService sessions = mock(SessionService.class);
    private final PasswordService passwords = mock(PasswordService.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new AuthController(auth, otp, sessions, passwords))
                .setControllerAdvice(new GlobalExceptionHandler()).build();
    }

    private ResultActions send(String path, String json) throws Exception {
        return mvc.perform(post("/api/v1/auth/" + path)
                .with(request -> {
                    request.setRemoteAddr(IP);
                    return request;
                })
                .header("X-Forwarded-For", "203.0.113.99")
                .contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void registrationReturnsChallenge() throws Exception {
        var expiry = Instant.parse("2026-12-16T10:00:00Z");
        when(auth.register(any(), eq(IP))).thenReturn(AuthDto.RegisterResponse.of(ID, expiry, 60));
        send("register", """
                {"phoneNumber":"0901234567","password":"Password1","displayName":"An","email":"a@example.com"}
                """).andExpect(status().isCreated())
                .andExpect(jsonPath("$.challengeId").value(ID.toString()))
                .andExpect(jsonPath("$.purpose").value("REGISTER"))
                .andExpect(jsonPath("$.expiresAt").value(expiry.toString()))
                .andExpect(jsonPath("$.resendAfterSeconds").value(60));
    }

    @Test
    void registrationVerificationHasNoToken() throws Exception {
        when(otp.verify(any())).thenReturn(Optional.empty());
        send("otp/verify", VERIFY).andExpect(status().isOk()).andExpect(content().string(""));
        verify(otp).verify(new OtpDto.VerifyOtpRequest(ID.toString(), "012345"));
    }

    @Test
    void recoveryVerificationReturnsOnlyResetToken() throws Exception {
        when(otp.verify(any())).thenReturn(Optional.of(new OtpDto.PasswordResetOtpResponse("reset")));
        send("otp/verify", VERIFY).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.resetToken").value("reset"))
                .andExpect(jsonPath("$.accessToken").doesNotExist())
                .andExpect(jsonPath("$.refreshToken").doesNotExist());
    }

    @Test
    void resendUsesRemoteAddress() throws Exception {
        send("otp/resend", RESEND).andExpect(status().isNoContent()).andExpect(content().string(""));
        verify(otp).resend(ID, IP);
    }

    @Test
    void loginReturnsTokensWithoutOtp() throws Exception {
        when(auth.login(new AuthDto.LoginRequest("0901234567", "Password1"), IP))
                .thenReturn(new AuthDto.LoginResponse("access", "refresh", new AuthDto.LoginProfile("1", "An", null)));
        send("login", LOGIN).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.user.userId").value("1"))
                .andExpect(jsonPath("$.accessToken").value("access"))
                .andExpect(jsonPath("$.refreshToken").value("refresh"))
                .andExpect(jsonPath("$.challengeId").doesNotExist());
        verifyNoInteractions(otp);
    }

    @Test
    void refreshDoesNotNeedAccessToken() throws Exception {
        var now = Instant.parse("2026-12-16T10:00:00Z");
        when(sessions.refresh("refresh")).thenReturn(
                new AuthDto.RefreshTokenResponse("next", "rotated", now, now.plusSeconds(900)));
        send("refresh", TOKEN).andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.accessToken").value("next"))
                .andExpect(jsonPath("$.refreshToken").value("rotated"))
                .andExpect(jsonPath("$.accessTokenExpiresAt").value(now.toString()))
                .andExpect(jsonPath("$.refreshTokenExpiresAt").value(now.plusSeconds(900).toString()));
    }

    @Test
    void logoutAcceptsRefreshToken() throws Exception {
        send("logout", TOKEN).andExpect(status().isNoContent()).andExpect(content().string(""));
        verify(sessions).logout("refresh");
    }

    @Test
    void forgotReturnsAccepted() throws Exception {
        when(otp.forgot("0901234567", IP)).thenReturn(PasswordDto.ForgotPasswordResponse.of(ID));
        send("password/forgot", """
                {"phoneNumber":"0901234567"}
                """).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.purpose").value("RESET_PASSWORD"))
                .andExpect(jsonPath("$.challengeId").value(ID.toString()));
    }

    @Test
    void resetUsesNewPassword() throws Exception {
        send("password/reset", """
                {"resetToken":"reset","newPassword":"Password1"}
                """).andExpect(status().isNoContent()).andExpect(content().string(""));
        verify(passwords).reset(new PasswordDto.ResetPasswordRequest("reset", "Password1"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"register", "otp/verify", "otp/resend", "login", "refresh",
            "logout", "password/forgot", "password/reset"})
    void emptyObjectRejectedBeforeService(String path) throws Exception {
        send(path, "{}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(auth, otp, sessions, passwords);
    }

    @Test
    void malformedBodyUsesErrorEnvelope() throws Exception {
        send("login", "{").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(auth);
    }

    @Test
    void invalidCredentialsUseCommonHandler() throws Exception {
        when(auth.login(any(), eq(IP))).thenThrow(
                new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid"));
        send("login", LOGIN).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void loginAndResendIncludeRetryAfter() throws Exception {
        when(auth.login(any(), eq(IP))).thenThrow(new AuthService.RateLimited(900));
        doThrow(new AuthService.RateLimited(42)).when(otp).resend(ID, IP);
        send("login", LOGIN).andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "900"))
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));
        send("otp/resend", RESEND).andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "42"))
                .andExpect(jsonPath("$.error.code").value("RATE_LIMITED"));
    }
}
