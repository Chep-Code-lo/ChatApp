package com.example.chatapp.chat.service;

import com.example.chatapp.chat.dto.DirectChatDto.Message;
import com.example.chatapp.chat.repository.DirectChatRepository;
import com.example.chatapp.chat.service.DirectChatService.Changed;
import com.example.chatapp.common.exception.ApiException;
import com.example.chatapp.config.StorageProperties;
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
    private final Path root;
    private final TransactionTemplate transaction;
    private final ApplicationEventPublisher events;

    private record Saved(Message message, boolean attached) {}

    public DirectVoiceService(DirectChatService chat, DirectChatRepository repository, LocalFileStorage storage,
                              StorageProperties properties, PlatformTransactionManager manager,
                              ApplicationEventPublisher events) {
        this.chat = chat;
        this.repository = repository;
        this.storage = storage;
        this.root = properties.root().toAbsolutePath().normalize();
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
            attached = saved.attached();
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
        var prior = repository.sentMessage(me, client);
        if (prior.isPresent()) {
            return replay(prior.get(), id, key);
        }
        try {
            repository.insertVoice(id, me, client, key, size, duration);
        } catch (DuplicateKeyException conflict) {
            var existing = repository.sentMessage(me, client).orElseThrow(() -> conflict);
            return replay(existing, id, key);
        }
        Message saved = repository.sentMessage(me, client).orElseThrow();
        repository.onSent(id, peer, saved.messageId());
        events.publishEvent(new Changed(me, peer, id));
        return new Saved(saved, true);
    }

    private Saved replay(Message existing, long id, String uploaded) {
        if (existing.conversationId() == id && "VOICE".equals(existing.type())) {
            String previous = repository.voiceKey(id, existing.messageId()).orElseThrow(this::notFound);
            try {
                if (Files.mismatch(resolve(previous), resolve(uploaded)) == -1) {
                    return new Saved(existing, false);
                }
            } catch (IOException exception) {
                throw notFound();
            }
        }
        throw new ApiException(HttpStatus.CONFLICT, "CHAT_CLIENT_ID_CONFLICT", "Mã tin nhắn đã được sử dụng");
    }

    public FileSystemResource download(long me, long id, long messageId) {
        chat.conversation(me, id);
        Path file = resolve(repository.voiceKey(id, messageId).orElseThrow(this::notFound));
        if (!Files.isRegularFile(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            throw notFound();
        }
        return new FileSystemResource(file);
    }

    private Path resolve(String key) {
        if (!key.matches("upload-[0-9]+\\.bin")) {
            throw notFound();
        }
        return root.resolve(key);
    }

    private void discardIfUnattached(String key) {
        try {
            if (!repository.hasFile(key)) {
                Files.deleteIfExists(resolve(key));
            }
        } catch (IOException | RuntimeException failure) {
            log.warn("Unable to discard an unreferenced direct voice upload");
        }
    }

    private ApiException notFound() {
        return new ApiException(HttpStatus.NOT_FOUND, "CHAT_VOICE_NOT_FOUND", "Không tìm thấy bản ghi âm");
    }
}
