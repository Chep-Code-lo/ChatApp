package com.example.chatapp.common.push;

import com.example.chatapp.common.push.PushHandler.Notice;
import com.example.chatapp.config.StorageProperties;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Comparator;
import java.util.PriorityQueue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.LongAdder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

@Component
@Slf4j
public class PushQueue {
    record Job(UUID id, Notice notice, long expires, long due, int attempts, Set<String> retryDevices) {}
    private final PriorityQueue<Job> pending = new PriorityQueue<>(Comparator.comparingLong(Job::due));
    private final PriorityQueue<Job> calls = new PriorityQueue<>(Comparator.comparingLong(Job::due));
    private final Path directory;
    private final JsonMapper json;
    private final int capacity;
    private final FcmClient client;
    private FileChannel lock;
    private int inFlight;
    final LongAdder rejected = new LongAdder();
    final LongAdder expired = new LongAdder();

    public PushQueue(StorageProperties storage, PushProperties config, JsonMapper json, FcmClient client)
            throws IOException {
        this.client = client;
        this.json = json;
        capacity = config.maxPending();
        directory = storage.root().resolve(".push");
        if (!client.enabled()) return;
        Files.createDirectories(directory);
        lock = FileChannel.open(directory.resolve("owner.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        try {
            if (lock.tryLock() == null) throw new IOException("Push spool already in use");
            try (var files = Files.newDirectoryStream(directory, "*.json")) {
                for (Path file : files) {
                    try {
                        Job job = json.readValue(Files.readAllBytes(file), Job.class);
                        if (job == null || job.id() == null || job.notice() == null || !path(job).equals(file)) {
                            throw new IllegalArgumentException();
                        }
                        if (job.expires() <= System.currentTimeMillis()) {
                            Files.deleteIfExists(file);
                            expired.increment();
                        } else {
                            lane(job).add(job);
                        }
                    } catch (JacksonException | IllegalArgumentException corrupt) {
                        log.error("Invalid push job, quarantining {}", file.getFileName());
                        Files.move(file, file.resolveSibling(file.getFileName() + ".bad"), StandardCopyOption.REPLACE_EXISTING);
                    }
                }
            }
        } catch (IOException | RuntimeException failure) {
            lock.close();
            throw failure;
        }
    }

    public boolean enabled() { return client.enabled(); }

    private PriorityQueue<Job> lane(Job job) {
        return job.notice().channel() == PushHandler.Channel.CALL ? calls : pending;
    }

    public void offer(Notice notice) {
        if (!enabled()) return;
        synchronized (this) {
            if (size() >= capacity) {
                rejected.increment();
                log.error("Push spool capacity exceeded for {}", notice.channel());
                return;
            }
            inFlight++;
        }
        long now = System.currentTimeMillis();
        Job job = new Job(UUID.randomUUID(), notice, now + notice.ttl() * 1000L, now, 0, Set.of());
        persist(job);
        release(job);
    }

    synchronized int size() { return calls.size() + pending.size() + inFlight; }

    synchronized Job poll(long now, boolean urgent) {
        var ready = urgent ? calls : pending;
        if (ready.isEmpty() || ready.peek().due() > now) return null;
        inFlight++;
        return ready.remove();
    }

    synchronized void release(Job job) {
        inFlight--;
        lane(job).add(job);
    }

    void retry(Job job) {
        persist(job);
        release(job);
    }

    void finish(Job job) {
        synchronized (this) { inFlight--; }
        try {
            Files.deleteIfExists(path(job));
        } catch (IOException failure) {
            log.error("Could not remove completed push job {}", job.id());
        }
    }

    private Path path(Job job) { return directory.resolve(job.id() + ".json"); }

    private void persist(Job job) {
        Path tmp = directory.resolve(job.id() + ".tmp");
        try {
            Files.write(tmp, json.writeValueAsBytes(job));
            Files.move(tmp, path(job), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | JacksonException | SecurityException failure) {
            // Keep serving from memory if storage becomes unavailable.
            log.error("Push job {} is only recoverable in memory ({})", job.id(), failure.getClass().getSimpleName());
        }
    }

    @PreDestroy
    void close() throws IOException {
        if (lock != null) lock.close();
    }
}
