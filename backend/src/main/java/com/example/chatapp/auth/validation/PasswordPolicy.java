package com.example.chatapp.auth.validation;

import org.springframework.http.HttpStatus;

import com.example.chatapp.common.exception.ApiException;

public final class PasswordPolicy {

    private static final int MIN_LENGTH = 8;
    private static final int MAX_LENGTH = 64;

    private static final String ERROR_CODE = "WEAK_PASSWORD";

    private static final String ERROR_MESSAGE =
            "Mật khẩu phải ít nhất 8 kí tự, gồm ít nhất một chữ và một số.";

    private PasswordPolicy() {
    }

    public static void validate(String password) {
        if (password == null) {
            throw weakPassword();
        }

        int length = 0;
        boolean hasLetter = false;
        boolean hasDigit = false;

        for (int index = 0; index < password.length(); ) {
            int codePoint = password.codePointAt(index);
            index += Character.charCount(codePoint);

            length++;

            if (length > MAX_LENGTH) {
                throw weakPassword();
            }

            if (Character.isLetter(codePoint)) {
                hasLetter = true;
            } else if (Character.isDigit(codePoint)) {
                hasDigit = true;
            }
        }

        if (length < MIN_LENGTH || !hasLetter || !hasDigit) {
            throw weakPassword();
        }
    }

    private static ApiException weakPassword() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                ERROR_CODE,
                ERROR_MESSAGE
        );
    }
}