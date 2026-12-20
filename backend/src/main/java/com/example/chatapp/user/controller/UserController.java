package com.example.chatapp.user.controller;

import java.util.Optional;
import java.util.UUID;

import jakarta.validation.Valid;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import com.example.chatapp.auth.dto.TotpDto;
import com.example.chatapp.auth.service.AuthService;
import com.example.chatapp.auth.service.PasswordService;
import com.example.chatapp.auth.service.TotpService;
import com.example.chatapp.common.dto.ApiError;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.security.AuthenticatedUser;
import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.user.dto.DeviceDto;
import com.example.chatapp.user.dto.SettingsDto;
import com.example.chatapp.user.dto.UserDto;
import com.example.chatapp.user.service.UserDeviceService;
import com.example.chatapp.user.service.UserService;
import com.example.chatapp.user.service.UserSettingsService;

@RestController
@RequestMapping("/api/v1/users")
public class UserController {
    private final UserService users;
    private final PasswordService passwords;
    private final UserSettingsService settings;
    private final UserDeviceService devices;
    private final Optional<TotpService> totp;

    public UserController(UserService users, PasswordService passwords,
                          UserSettingsService settings, UserDeviceService devices) {
        this(users, passwords, settings, devices, Optional.empty());
    }

    @Autowired
    public UserController(UserService users, PasswordService passwords,
                          UserSettingsService settings, UserDeviceService devices,
                          Optional<TotpService> totp) {
        this.users = users;
        this.passwords = passwords;
        this.settings = settings;
        this.devices = devices;
        this.totp = totp;
    }

    @GetMapping("/me")
    public UserDto.MyProfile me(@AuthenticatedUser CurrentUser owner) {
        return users.me(owner);
    }

    @GetMapping("/{userId:[0-9]+}")
    public UserDto.PublicProfile publicProfile(@AuthenticatedUser CurrentUser owner, @PathVariable("userId") long userId) {
        if (userId <= 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Mã người dùng không hợp lệ.");
        }
        return users.publicProfile(owner, userId);
    }

    @PatchMapping("/me")
    public UserDto.MyProfile update(@AuthenticatedUser CurrentUser owner,
                                    @Valid @RequestBody UserDto.UpdateProfileRequest body) {
        return users.update(owner, body);
    }

    @PutMapping("/me/avatar")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setAvatar(@AuthenticatedUser CurrentUser owner,
                          @Valid @RequestBody UserDto.UpdateAvatarRequest body) {
        users.setAvatar(owner, body.fileId());
    }

    @DeleteMapping("/me/avatar")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeAvatar(@AuthenticatedUser CurrentUser owner) {
        users.removeAvatar(owner);
    }

    @PutMapping("/me/cover")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void setCover(@AuthenticatedUser CurrentUser owner,
                         @Valid @RequestBody UserDto.UpdateAvatarRequest body) {
        users.changeCover(owner, body.fileId());
    }

    @DeleteMapping("/me/cover")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeCover(@AuthenticatedUser CurrentUser owner) {
        users.changeCover(owner, null);
    }

    @PutMapping("/me/blocks/{peer}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void block(@AuthenticatedUser CurrentUser owner, @PathVariable("peer") long peer) {
        users.changeBlock(owner, peer, true);
    }

    @DeleteMapping("/me/blocks/{peer}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unblock(@AuthenticatedUser CurrentUser owner, @PathVariable("peer") long peer) {
        users.changeBlock(owner, peer, false);
    }

    @PutMapping("/me/password")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changePassword(@AuthenticatedUser CurrentUser owner,
                               @Valid @RequestBody UserDto.ChangePasswordRequest body) {
        passwords.change(owner, body.currentPassword(), body.newPassword());
    }

    @DeleteMapping("/me")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteAccount(@AuthenticatedUser CurrentUser owner,
                              @Valid @RequestBody UserDto.DeleteAccountRequest body) {
        passwords.deactivate(owner, body.currentPassword());
    }

    @GetMapping("/me/2fa")
    public TotpDto.TotpStatusResponse totpStatus(@AuthenticatedUser CurrentUser owner) {
        return requireTotp().status(owner);
    }

    @PostMapping("/me/2fa/setup")
    public ResponseEntity<TotpDto.SetupTotpResponse> setupTotp(@AuthenticatedUser CurrentUser owner,
                                                               @Valid @RequestBody TotpDto.SetupTotpRequest body) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(requireTotp().setup(owner, body.currentPassword()));
    }

    @PostMapping("/me/2fa/enable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void enableTotp(@AuthenticatedUser CurrentUser owner,
                           @Valid @RequestBody TotpDto.EnableTotpRequest body) {
        requireTotp().enable(owner, body.code());
    }

    @PostMapping("/me/2fa/disable")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void disableTotp(@AuthenticatedUser CurrentUser owner,
                            @Valid @RequestBody TotpDto.DisableTotpRequest body) {
        requireTotp().disable(owner, body.currentPassword(), body.code());
    }

    private TotpService requireTotp() {
        return totp.orElseThrow(() -> new ApiException(HttpStatus.SERVICE_UNAVAILABLE,
                "SERVICE_UNAVAILABLE", "Dịch vụ xác thực 2 bước tạm thời không khả dụng."));
    }

    @GetMapping("/me/settings")
    public SettingsDto.SettingsResponse settings(@AuthenticatedUser CurrentUser owner) {
        return settings.get(owner);
    }

    @PatchMapping("/me/settings")
    public SettingsDto.SettingsResponse updateSettings(@AuthenticatedUser CurrentUser owner,
            @Valid @RequestBody SettingsDto.UpdateSettingsRequest body) {
        return settings.update(owner, body);
    }

    @PutMapping("/me/devices/{deviceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void register(@AuthenticatedUser CurrentUser owner, @PathVariable("deviceId") String deviceId,
                         @Valid @RequestBody DeviceDto.RegisterDeviceRequest body) {
        devices.register(owner, parseDeviceId(deviceId), body);
    }

    @DeleteMapping("/me/devices/{deviceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unregister(@AuthenticatedUser CurrentUser owner, @PathVariable("deviceId") String deviceId) {
        devices.unregister(owner, parseDeviceId(deviceId));
    }

    private static UUID parseDeviceId(String value) {
        try {
            UUID id = UUID.fromString(value);
            if (id.toString().equalsIgnoreCase(value)) {
                return id;
            }
        } catch (IllegalArgumentException ignored) {
            // Handle malformed and abbreviated UUIDs with the same API error.
        }
        throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Mã thiết bị không hợp lệ.");
    }

    @ExceptionHandler(AuthService.RateLimited.class)
    public ResponseEntity<ApiError> rateLimited(AuthService.RateLimited ex) {
        return ResponseEntity.status(ex.getStatus())
                .header(HttpHeaders.RETRY_AFTER, Long.toString(ex.getRetryAfterSeconds()))
                .body(ApiError.of(ex.getCode(), ex.getMessage()));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentTypeMismatchException.class})
    public ResponseEntity<ApiError> invalidInput() {
        return ResponseEntity.badRequest().body(ApiError.of("VALIDATION_ERROR", "Dữ liệu đầu vào không hợp lệ."));
    }
}
