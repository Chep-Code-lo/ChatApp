package com.example.chatapp.chat.service;

import com.example.chatapp.media.service.StorageQuota;
import com.example.chatapp.chat.dto.DirectChatDto.Message;
import com.example.chatapp.chat.repository.DirectChatRepository;
import com.example.chatapp.chat.service.DirectChatService.Changed;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.common.ratelimit.MessageRateLimit;
import com.example.chatapp.media.storage.LocalFileStorage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

/** Compatibility path for multipart DIRECT clients. Shared sends use MessageSendService. */
@Deprecated
@Service
public class DirectVoiceService {
    private static final Logger log = LoggerFactory.getLogger(DirectVoiceService.class);
    private final Semaphore uploads = new Semaphore(4);
    private final DirectChatService chat;
    private final DirectChatRepository repository;
    private final LocalFileStorage storage;
    private final TransactionTemplate transaction;
    private final ApplicationEventPublisher events;
    private final MessageSendService delivery;
    private final MessageRateLimit limit;
    private final StorageQuota quota;

    private record Saved(Message message, String previousKey) {}
    public record Playback(FileSystemResource resource, String mimeType) {}

    public DirectVoiceService(DirectChatService chat, DirectChatRepository repository, LocalFileStorage storage,
                              PlatformTransactionManager manager,
                              ApplicationEventPublisher events, MessageSendService delivery,
                              MessageRateLimit limit, StorageQuota quota) {
        this.quota = quota;
        this.delivery = delivery;
        this.limit = limit;
        this.chat = chat;
        this.repository = repository;
        this.storage = storage;
        this.transaction = new TransactionTemplate(manager);
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.events = events;
    }

    public Message send(long me, long id, UUID clientId, MultipartFile audio) {
        chat.conversation(me, id);
        if (audio.getSize() <= 0 || audio.getSize() > VoiceRecording.MAX_BYTES) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "INVALID_VOICE_SIZE", "Bản ghi phải nằm trong giới hạn 5 MB");
        }
        if (!uploads.tryAcquire()) {
            throw new ApiException(HttpStatus.TOO_MANY_REQUESTS, "VOICE_UPLOAD_BUSY", "Vui lòng thử tải bản ghi lại sau");
        }
        String key = null;
        boolean attached = false;
        try {
            int duration = VoiceRecording.durationMs(audio.getBytes());
            key = storage.store(audio);
            String uploaded = key;
            Saved saved = transaction.execute(status -> persist(me, id, clientId.toString(), uploaded, audio.getSize(), duration));
            attached = saved.previousKey() == null;
            // A retry only needs the immutable storage key while holding the row lock.
            if (!attached && Files.mismatch(resolve(saved.previousKey()), resolve(key)) != -1) throw conflict();
            return saved.message();
        } catch (IOException exception) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "VOICE_READ_FAILED", "Không thể đọc bản ghi âm");
        } finally {
            if (key != null && !attached) {
                discardIfUnattached(key);
            }
            uploads.release();
        }
    }

    private Saved persist(long me, long id, String client, String key, long size, int duration) {
        long peer = repository.lockPeer(me, id).orElseThrow(this::notFound);
        repository.requireContact(me, peer);
        var prior = repository.sentMessage(me, client);
        if (prior.isPresent()) {
            return replay(prior.get(), id);
        }
        quota.lockAndCheck(me, size);
        limit.acquire(me, 1);
        try {
            repository.insertVoice(id, me, client, key, size, duration);
        } catch (DuplicateKeyException conflict) {
            var existing = repository.sentMessage(me, client).orElseThrow(() -> conflict);
            return replay(existing, id);
        }
        Message saved = repository.sentMessage(me, client).orElseThrow();
        repository.onSent(id, peer, saved.messageId());
        delivery.notifyDirectSend(me, peer, saved.messageId());
        events.publishEvent(new Changed(me, peer, id));
        return new Saved(saved, null);
    }

    private Saved replay(Message existing, long id) {
        if (existing.conversationId() != id || !"VOICE".equals(existing.type())) throw conflict();
        var previous = repository.voiceFile(id, existing.messageId()).orElseThrow(this::notFound);
        return new Saved(existing, previous.storageKey());
    }

    private static ApiException conflict() {
        return new ApiException(HttpStatus.CONFLICT, "CHAT_CLIENT_ID_CONFLICT", "Mã tin nhắn đã được sử dụng");
    }

    public Playback playback(long me, long id, long messageId) {
        chat.conversation(me, id);
        var metadata = repository.voiceFile(id, messageId).orElseThrow(this::notFound);
        Path file = resolve(metadata.storageKey());
        if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw notFound();
        return new Playback(new FileSystemResource(file), metadata.mimeType());
    }

    private Path resolve(String key) {
        try {
            return storage.resolve(key);
        } catch (IllegalArgumentException invalid) {
            throw notFound();
        }
    }

    private void discardIfUnattached(String key) {
        try {
            if (!repository.hasFile(key)) {
                storage.deleteIfExists(key);
            }
        } catch (RuntimeException failure) {
            log.warn("Unable to discard an unreferenced direct voice upload");
        }
    }

    private ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "CHAT_VOICE_NOT_FOUND", "Không tìm thấy bản ghi âm");
    }
}
