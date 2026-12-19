package com.example.chatapp.auth.service;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;

import com.example.chatapp.auth.entity.OtpPurpose;

final class OtpMailQueue implements OtpService.MailQueue, AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(OtpMailQueue.class);
    private static final int MAX_RETRIES = 3;

    @FunctionalInterface
    interface Sender {
        void send(String email, OtpPurpose purpose, String code);
    }

    private final Sender sender;
    private final ScheduledThreadPoolExecutor executor;
    private final Semaphore slots;

    OtpMailQueue(Sender sender, int workers, int capacity) {
        if (workers < 1 || capacity < 1) {
            throw new IllegalArgumentException("OTP mail workers and capacity must be positive");
        }
        this.sender = sender;
        this.slots = new Semaphore(capacity);
        this.executor = new ScheduledThreadPoolExecutor(workers,
                Thread.ofPlatform().daemon().name("otp-mail-", 1).factory());
        executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
    }

    @Override
    public void enqueue(String email, OtpPurpose purpose, String code) {
        // One permit covers the initial attempt and every delayed retry.
        if (!slots.tryAcquire()) {
            log.warn("OTP mail queue full");
            return;
        }
        schedule(email, purpose, code, 0, System.nanoTime());
    }

    private void schedule(String email, OtpPurpose purpose, String code, int retry, long queuedAt) {
        long delay = retry == 0 ? 0 : 1L << (retry - 1);
        try {
            executor.schedule(() -> {
                if (System.nanoTime() - queuedAt >= TimeUnit.MINUTES.toNanos(5)) {
                    slots.release();
                    log.warn("OTP mail expired in queue");
                    return;
                }
                try {
                    sender.send(email, purpose, code);
                } catch (RuntimeException failure) {
                    // Provider exceptions can include the recipient and message content.
                    if (retry < MAX_RETRIES) {
                        schedule(email, purpose, code, retry + 1, queuedAt);
                        return;
                    }
                    log.warn("OTP mail delivery failed after all retries");
                }
                slots.release();
            }, delay, TimeUnit.SECONDS);
        } catch (RejectedExecutionException stopped) {
            slots.release();
            log.warn("OTP mail queue stopped");
        }
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    void logQueueDepth() {
        log.info("OTP queue waiting={} active={}", executor.getQueue().size(), executor.getActiveCount());
    }

    @Override
    public void close() {
        executor.shutdownNow();
    }
}
