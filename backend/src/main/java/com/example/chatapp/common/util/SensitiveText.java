package com.example.chatapp.common.util;

import java.util.regex.Pattern;

/** Shared disclosure check before sending text to an external provider. */
public final class SensitiveText {
    private SensitiveText() {}

    private static final Pattern CREDENTIAL = Pattern.compile(
            "(?iuU)(?<![\\p{L}])(?:otp|pin|pass(?:word|code)?|pwd|mật\\s*(?:khẩu|mã)|mat khau|"
            + "mã\\s*(?:xác (?:thực|minh)|đăng nhập|bảo mật)|verification code|security code|"
            + "bearer|authorization|cookie|(?:access|refresh)[ _-]?token|token|api[ _-]?key|secret|"
            + "private key|recovery code|验证码|認証コード|인증번호|รหัสผ่าน)(?![\\p{L}])"
            + "|(?<![\\d/.-])(?!(?:19|20)\\d\\d(?:[-/]\\d|\\b))\\d{4,8}(?![\\d/.-]|\\s*(?:đ|vnd|usd|₫))|[a-zA-Z0-9_+/=-]{28,}|eyJ[\\w-]+\\.[\\w-]+\\.");

    public static boolean containsCredentials(String text) {
        return text == null || CREDENTIAL.matcher(text).find();
    }
}
