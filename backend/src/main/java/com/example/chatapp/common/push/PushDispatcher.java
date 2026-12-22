package com.example.chatapp.common.push;

import com.example.chatapp.auth.repository.UserDeviceRepository;
import com.example.chatapp.common.push.PushHandler.Channel;
import com.example.chatapp.common.push.PushHandler.Delivery;
import com.example.chatapp.common.push.PushQueue.Job;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.LongAdder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@Slf4j
public class PushDispatcher {
    private final PushQueue queue;
    private final FcmClient client;
    private final UserDeviceRepository devices;
    private final PushProperties config;
    private final Map<Channel, PushHandler> handlers = new EnumMap<>(Channel.class);
    private final ThreadPoolExecutor workers, senders, callWorkers, callSenders;
    private final LongAdder sent = new LongAdder(), failed = new LongAdder(), retried = new LongAdder();
    private final LongAdder saturated = new LongAdder(), invalidated = new LongAdder();

    public PushDispatcher(PushQueue queue, FcmClient client, UserDeviceRepository devices,
                          PushProperties config, List<PushHandler> handlers) {
        this.queue = queue;
        this.client = client;
        this.devices = devices;
        this.config = config;
        for (var handler : handlers) this.handlers.put(handler.channel(), handler);
        workers = pool("push-dispatch-", config.dispatchThreads(), config.dispatchQueueSize());
        senders = senderPool("push-send-", config.senderThreads());
        // A large group fan-out must not consume the ringing window of an unrelated call.
        callWorkers = pool("call-dispatch-", config.dispatchThreads(), config.dispatchQueueSize());
        callSenders = senderPool("call-send-", config.callSenderThreads());
    }

    private ThreadPoolExecutor senderPool(String name, int threads) {
        var executor = pool(name, threads, config.senderQueueSize());
        // Only dispatch workers can block here. Never run network I/O on an event or scheduler thread.
        executor.setRejectedExecutionHandler((task, pool) -> {
            saturated.increment();
            try {
                while (!pool.isShutdown()) {
                    if (pool.getQueue().offer(task, 100, TimeUnit.MILLISECONDS)) return;
                }
            } catch (InterruptedException stop) {
                Thread.currentThread().interrupt();
            }
            throw new RejectedExecutionException();
        });
        return executor;
    }

    private static ThreadPoolExecutor pool(String name, int threads, int capacity) {
        return new ThreadPoolExecutor(threads, threads, 0, TimeUnit.SECONDS, new ArrayBlockingQueue<>(capacity),
                Thread.ofPlatform().name(name, 0).factory());
    }

    @Scheduled(fixedDelayString = "${app.push.poll-ms:200}")
    public void drain() {
        drain(callWorkers, true);
        drain(workers, false);
    }

    private void drain(ThreadPoolExecutor dispatch, boolean urgent) {
        for (int i = 0; i < config.dispatchQueueSize() + config.dispatchThreads(); i++) {
            Job job = queue.poll(System.currentTimeMillis(), urgent);
            if (job == null) break;
            try {
                dispatch.execute(() -> process(job));
            } catch (RejectedExecutionException busy) {
                saturated.increment();
                queue.release(job);
                break;
            }
        }
    }

    private void process(Job job) {
        if (job.expires() <= System.currentTimeMillis()) {
            queue.expired.increment();
            queue.finish(job);
            return;
        }
        try {
            Delivery delivery = handlers.get(job.notice().channel()).resolve(job.notice());
            var sender = job.notice().channel() == Channel.CALL ? callSenders : senders;
            var results = new ExecutorCompletionService<Attempt>(sender);
            int submitted = 0;
            for (String token : delivery.devices()) {
                if (!job.retryDevices().isEmpty() && !job.retryDevices().contains(fingerprint(token))) continue;
                results.submit(() -> send(job, delivery, token));
                submitted++;
            }
            Set<String> pending = new HashSet<>();
            long wait = 0;
            for (int i = 0; i < submitted; i++) {
                var attempt = results.take().get();
                if (attempt != null) {
                    pending.add(attempt.device());
                    wait = Math.max(wait, attempt.retryAfter());
                }
            }
            if (pending.isEmpty()) queue.finish(job);
            else retry(job, pending, wait);
        } catch (InterruptedException stop) {
            Thread.currentThread().interrupt();
            queue.release(job);
        } catch (RejectedExecutionException stop) {
            queue.release(job);
        } catch (DataAccessException failure) {
            failed.increment();
            retry(job, job.retryDevices(), 0);
        } catch (ExecutionException | RuntimeException unexpected) {
            failed.increment();
            log.error("Push job {} failed ({})", job.id(), unexpected.getClass().getSimpleName());
            queue.finish(job);
        }
    }

    private record Attempt(String device, long retryAfter) {}

    private Attempt send(Job job, Delivery delivery, String token) throws InterruptedException {
        long remaining = job.expires() - System.currentTimeMillis();
        if (remaining <= 0) {
            queue.expired.increment();
            return null;
        }
        var android = Map.of("priority", delivery.priority(), "ttl", ((remaining + 999) / 1000) + "s");
        try {
            var result = client.send(token, delivery.data(), android);
            if (result.outcome() == FcmClient.Outcome.SENT) {
                sent.increment();
                return null;
            }
            failed.increment();
            if (result.outcome() == FcmClient.Outcome.UNREGISTERED) {
                try {
                    invalidated.add(devices.deleteUnregisteredToken(token));
                } catch (DataAccessException failure) {
                    log.warn("Unregistered device cleanup failed ({})", failure.getClass().getSimpleName());
                }
            }
            if (result.retryable()) return new Attempt(fingerprint(token), result.retryAfterSeconds());
            log.warn("FCM rejected {} notification ({})", job.notice().channel(), result.outcome());
            return null;
        } catch (IOException unavailable) {
            failed.increment();
            return new Attempt(fingerprint(token), 0);
        }
    }

    private void retry(Job job, Set<String> pending, long retryAfter) {
        long now = System.currentTimeMillis();
        long base = 1000L << job.attempts();
        long delay = Math.max(TimeUnit.SECONDS.toMillis(retryAfter), base) + ThreadLocalRandom.current().nextLong(base);
        if (job.attempts() + 1 >= config.maxAttempts() || delay < 0 || delay >= job.expires() - now) {
            queue.expired.increment();
            queue.finish(job);
            return;
        }
        retried.increment();
        queue.retry(new Job(job.id(), job.notice(), job.expires(), now + delay, job.attempts() + 1, pending));
    }

    private static String fingerprint(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Scheduled(fixedDelayString = "${app.push.metrics-ms:60000}", initialDelayString = "${app.push.metrics-ms:60000}")
    public void metrics() {
        if (queue.enabled()) log.info("Push pending={}/{} dispatchWaiting={} dispatchActive={} sendWaiting={} "
                        + "sendActive={} callDispatchWaiting={} callDispatchActive={} callSendWaiting={} callSendActive={} "
                        + "saturated={} rejected={} sent={} failed={} retries={} expired={} invalidated={}",
                queue.size(), config.maxPending(), workers.getQueue().size(), workers.getActiveCount(),
                senders.getQueue().size(), senders.getActiveCount(),
                callWorkers.getQueue().size(), callWorkers.getActiveCount(),
                callSenders.getQueue().size(), callSenders.getActiveCount(), saturated.sum(), queue.rejected.sum(),
                sent.sum(), failed.sum(), retried.sum(), queue.expired.sum(), invalidated.sum());
    }

    @PreDestroy
    public void close() {
        callWorkers.shutdownNow();
        callSenders.shutdownNow();
        workers.shutdownNow();
        senders.shutdownNow();
    }
}
