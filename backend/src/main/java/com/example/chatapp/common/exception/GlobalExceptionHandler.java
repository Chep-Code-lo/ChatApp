package com.example.chatapp.common.exception;

import java.util.Collections;
import java.util.IdentityHashMap;

import com.example.chatapp.common.dto.ApiError;
import com.example.chatapp.common.ratelimit.MessageRateLimit;

import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;

@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {
    @ExceptionHandler(ApiException.class)
    public ResponseEntity<ApiError> handleApiException(
            ApiException exception, HttpServletResponse response) {

        if (response.isCommitted()) {
            throw exception;
        }

        if (exception.getStatus() == HttpStatus.INTERNAL_SERVER_ERROR) {
            return internalError(exception);
        }

        if (exception instanceof MessageRateLimit.Exceeded limit) {
            response.setHeader("Retry-After", Long.toString(limit.retryAfter()));
        }
        if (exception instanceof com.example.chatapp.ai.provider.AiProvider.RateLimited limit) {
            response.setHeader("Retry-After", Long.toString(limit.retryAfter()));
        }
        return ResponseEntity.status(exception.getStatus())
                .body(ApiError.of(
                        exception.getCode(),
                        exception.getMessage()));
    }

    @ExceptionHandler({
            MethodArgumentNotValidException.class,
            HttpMessageNotReadableException.class,
            MissingServletRequestParameterException.class,
            MethodArgumentTypeMismatchException.class,
            MissingServletRequestPartException.class
    })
    public ResponseEntity<ApiError> handleValidationException() {
        return ResponseEntity.badRequest().body(
                ApiError.of("VALIDATION_ERROR", "Dữ liệu đầu vào không hợp lệ"));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiError> handleUploadTooLarge(
            MaxUploadSizeExceededException exception) {
        ApiError body = ApiError.of(
                "FILE_TOO_LARGE",
                "Dung lượng tệp vượt quá giới hạn cho phép.");

        return ResponseEntity.status(exception.getStatusCode()).body(body);
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiError> handleUnsupportedMediaType(
            HttpMediaTypeNotSupportedException exception) {

        return ResponseEntity.status(exception.getStatusCode())
                .headers(exception.getHeaders())
                .body(ApiError.of(
                        "UNSUPPORTED_MEDIA_TYPE",
                        "Định dạng nội dung yêu cầu không được hỗ trợ."));
    }

    @ExceptionHandler({
            NoHandlerFoundException.class,
            NoResourceFoundException.class
    })
    public ResponseEntity<ApiError> handleNotFound() {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiError.of(
                        "NOT_FOUND",
                        "Không tìm thấy tài nguyên."));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiError> handleUnexpected(
            Exception exception, HttpServletResponse response) throws Exception {

        if (response.isCommitted() || shouldDelegate(exception)) {
            throw exception;
        }

        return internalError(exception);
    }

    private static boolean shouldDelegate(Throwable error) {
        var seen = Collections.newSetFromMap(
                new IdentityHashMap<Throwable, Boolean>());

        for (Throwable cause = error; cause != null && seen.add(cause); cause = cause.getCause()) {

            if (cause instanceof ErrorResponse
                    || cause instanceof AuthenticationException
                    || cause instanceof AccessDeniedException
                    || AnnotatedElementUtils.hasAnnotation(
                            cause.getClass(), ResponseStatus.class)) {
                return true;
            }
        }

        return false;
    }

    private static ResponseEntity<ApiError> internalError(
            Exception exception) {

        log.error(
                "Unhandled request failure, type={}",
                exception.getClass().getName());

        return ResponseEntity.internalServerError()
                .body(ApiError.of(
                        "INTERNAL_ERROR",
                        "Đã xảy ra lỗi máy chủ."));
    }
}
