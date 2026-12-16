package com.example.chatapp.auth.controller;

import java.util.UUID;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.chatapp.auth.dto.AuthDto;
import com.example.chatapp.auth.dto.OtpDto;
import com.example.chatapp.auth.dto.PasswordDto;
import com.example.chatapp.auth.service.AuthService;
import com.example.chatapp.auth.service.OtpService;
import com.example.chatapp.auth.service.PasswordService;
import com.example.chatapp.auth.service.SessionService;
import com.example.chatapp.common.dto.ApiError;

@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
    private final AuthService auth;
    private final OtpService otp;
    private final SessionService sessions;
    private final PasswordService passwords;

    public AuthController(AuthService auth, OtpService otp, SessionService sessions, PasswordService passwords) {
        this.auth = auth;
        this.otp = otp;
        this.sessions = sessions;
        this.passwords = passwords;
    }

    @PostMapping("/register")
    public ResponseEntity<AuthDto.RegisterResponse> register(
            @Valid @RequestBody AuthDto.RegisterRequest body, HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(auth.register(body, request.getRemoteAddr()));
    }

    @PostMapping("/otp/verify")
    public ResponseEntity<OtpDto.PasswordResetOtpResponse> verify(
            @Valid @RequestBody OtpDto.VerifyOtpRequest body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(otp.verify(body).orElse(null));
    }

    @PostMapping("/otp/resend")
    public ResponseEntity<Void> resend(
            @Valid @RequestBody OtpDto.ResendOtpRequest body, HttpServletRequest request) {
        otp.resend(UUID.fromString(body.challengeId()), request.getRemoteAddr());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/login")
    public ResponseEntity<AuthDto.LoginResponse> login(
            @Valid @RequestBody AuthDto.LoginRequest body, HttpServletRequest request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(auth.login(body, request.getRemoteAddr()));
    }

    @PostMapping("/refresh")
    public ResponseEntity<AuthDto.RefreshTokenResponse> refresh(
            @Valid @RequestBody AuthDto.RefreshTokenRequest body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(sessions.refresh(body.refreshToken()));
    }

    @PostMapping("/logout")
    public ResponseEntity<Void> logout(@Valid @RequestBody AuthDto.RefreshTokenRequest body) {
        sessions.logout(body.refreshToken());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/password/forgot")
    public ResponseEntity<PasswordDto.ForgotPasswordResponse> forgot(
            @Valid @RequestBody PasswordDto.ForgotPasswordRequest body, HttpServletRequest request) {
        return ResponseEntity.accepted().body(otp.forgot(body.phoneNumber(), request.getRemoteAddr()));
    }

    @PostMapping("/password/reset")
    public ResponseEntity<Void> reset(@Valid @RequestBody PasswordDto.ResetPasswordRequest body) {
        passwords.reset(body);
        return ResponseEntity.noContent().build();
    }

    @ExceptionHandler(AuthService.RateLimited.class)
    public ResponseEntity<ApiError> rateLimited(AuthService.RateLimited ex) {
        return ResponseEntity.status(ex.getStatus())
                .header(HttpHeaders.RETRY_AFTER, Long.toString(ex.getRetryAfterSeconds()))
                .body(ApiError.of(ex.getCode(), ex.getMessage()));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiError> malformedJson() {
        return ResponseEntity.badRequest().body(ApiError.of("VALIDATION_ERROR", "Dữ liệu đầu vào không hợp lệ."));
    }
}
