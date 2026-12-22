package com.example.chatapp.auth.validation;

import java.util.regex.Pattern;

import org.springframework.http.HttpStatus;

import com.example.chatapp.common.exception.ApiException;
import com.google.i18n.phonenumbers.NumberParseException;
import com.google.i18n.phonenumbers.PhoneNumberUtil;
import com.google.i18n.phonenumbers.PhoneNumberUtil.PhoneNumberFormat;

public final class PhoneNumberNormalizer {

    private static final PhoneNumberUtil PHONES = PhoneNumberUtil.getInstance();
    private static final Pattern PHONE_INPUT = Pattern.compile("[+]?[0-9() .-]+");

    private PhoneNumberNormalizer() {
    }

    public static String normalize(String input) {
        if (input == null || input.length() > 250) {
            throw invalidPhone();
        }

        String value = input.strip();
        if (!PHONE_INPUT.matcher(value).matches()) {
            throw invalidPhone();
        }

        try {
            var number = PHONES.parse(value, "VN");
            if (!PHONES.isValidNumber(number)) {
                throw invalidPhone();
            }
            return PHONES.format(number, PhoneNumberFormat.E164);
        } catch (NumberParseException ex) {
            throw invalidPhone();
        }
    }

    private static ApiException invalidPhone() {
        return new ApiException(
                HttpStatus.BAD_REQUEST,
                "VALIDATION_ERROR",
                "Số điện thoại không hợp lệ."
        );
    }
}
