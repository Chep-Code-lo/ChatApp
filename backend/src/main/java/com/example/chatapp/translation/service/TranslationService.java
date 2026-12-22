package com.example.chatapp.translation.service;

import com.example.chatapp.common.dto.CursorPage;
import com.example.chatapp.common.util.SensitiveText;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.translation.dto.TranslationDto.Language;
import com.example.chatapp.translation.dto.TranslationDto.Translation;
import com.example.chatapp.translation.repository.TranslationRepository;
import com.example.chatapp.translation.repository.TranslationRepository.Source;
import com.example.chatapp.user.repository.LanguageRepository;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Limit;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionSynchronizationManager;

@Service
@RequiredArgsConstructor
public class TranslationService {
    private static final Pattern LANGUAGE = Pattern.compile("[A-Za-z]+(?:-[A-Za-z0-9]+)*");
    private final LanguageRepository languages;
    private final TranslationRepository repository;
    private final TranslationProvider provider;
    private final ConcurrentHashMap<Key, CompletableFuture<Void>> inFlight = new ConcurrentHashMap<>();

    private record Key(long messageId, String target) {}

    public CursorPage<Language> languages(String cursor, int limit) {
        if (limit < 1 || (cursor != null && !validCode(cursor))) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "Phân trang không hợp lệ.");
        }
        int size = Math.min(limit, 50);
        var rows = languages.findByCodeGreaterThanOrderByCodeAsc(cursor == null ? "" : cursor, Limit.of(size + 1));
        var items = rows.stream().limit(size).map(row -> new Language(row.getCode(), row.getDisplayName())).toList();
        return CursorPage.of(items, rows.size() > size ? items.getLast().code() : null);
    }

    public Translation get(long userId, long messageId, String target) {
        var cached = lookup(userId, messageId, target).cached();
        if (cached == null) throw notFound();
        return cached;
    }

    public Translation translate(long userId, long messageId, String target) {
        // Even an empty Spring synchronization scope may retain a JDBC connection until method exit.
        if (TransactionSynchronizationManager.isActualTransactionActive()
                || TransactionSynchronizationManager.isSynchronizationActive()) {
            throw new IllegalTransactionStateException("Translation requires a transaction-free caller");
        }
        var source = lookup(userId, messageId, target);
        if (source.cached() != null) return source.cached();

        // Share only a completion signal, never another member's authorization or response.
        var key = new Key(messageId, target);
        var signal = new CompletableFuture<Void>();
        var pending = inFlight.putIfAbsent(key, signal);
        if (pending != null) {
            await(pending);
        } else {
            try {
                // The previous request may have committed between lookup and putIfAbsent.
                var current = lookup(userId, messageId, target);
                if (current.cached() == null) {
                    if (SensitiveText.containsCredentials(current.originalText())) {
                        throw new ApiException(HttpStatus.BAD_REQUEST, "SENSITIVE_CONTENT",
                                "Không gửi nội dung nhạy cảm tới dịch vụ dịch.");
                    }
                    var result = provider.translate(current.originalText(), target);
                    repository.saveIfVisible(userId, messageId, target, result.sourceLanguage(),
                            result.translatedText(), result.provider());
                }
                signal.complete(null);
            } catch (RuntimeException failure) {
                signal.completeExceptionally(failure);
                throw failure;
            } finally {
                inFlight.remove(key, signal);
            }
        }
        return get(userId, messageId, target);
    }

    private Source lookup(long userId, long messageId, String target) {
        if (messageId < 1 || !validCode(target)) {
            throw invalid();
        }
        var source = repository.findVisible(userId, messageId, target).orElseThrow(TranslationService::notFound);
        if (!source.supported() || !"TEXT".equals(source.type())) throw invalid();
        return source;
    }

    static boolean validCode(String value) {
        return value != null && value.length() <= 35 && LANGUAGE.matcher(value).matches();
    }

    private static void await(CompletableFuture<Void> pending) {
        try {
            pending.get(5, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw TranslationProvider.unavailable();
        } catch (TimeoutException timeout) {
            throw TranslationProvider.unavailable();
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) throw cause;
            throw TranslationProvider.unavailable();
        }
    }

    private static ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "NOT_FOUND", "Không tìm thấy bản dịch.");
    }

    private static ApiException invalid() {
        return new ApiException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                "Cần tin nhắn văn bản và ngôn ngữ đích được hỗ trợ.");
    }
}
