package com.example.chatapp.translation.service;

import com.example.chatapp.common.exception.ApiException;
import org.springframework.http.HttpStatus;

@FunctionalInterface
public interface TranslationProvider {
    record Result(String sourceLanguage, String translatedText, String provider) {}

    Result translate(String originalText, String targetLanguage);

    static ApiException unavailable() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "UPSTREAM_UNAVAILABLE",
                "Dịch vụ dịch thuật tạm thời không khả dụng.");
    }
}
