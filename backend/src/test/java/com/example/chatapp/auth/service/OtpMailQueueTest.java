package com.example.chatapp.auth.service;

import static org.junit.jupiter.api.Assertions.*;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import com.example.chatapp.auth.entity.OtpPurpose;

class OtpMailQueueTest {
    @Test
    void sendsOnWorkerAndRejectsOverflowWithoutBlockingCaller() throws Exception {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var calls = new AtomicInteger();
        var worker = new AtomicReference<Thread>();
        try (var queue = new OtpMailQueue((email, purpose, code) -> {
            worker.set(Thread.currentThread());
            calls.incrementAndGet();
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }, 1, 1)) {
            queue.enqueue("demo@example.invalid", OtpPurpose.REGISTER, "012345");
            assertTrue(started.await(3, TimeUnit.SECONDS));
            assertNotSame(Thread.currentThread(), worker.get());
            queue.enqueue("other@example.invalid", OtpPurpose.REGISTER, "123456");
            release.countDown();
        }
        assertEquals(1, calls.get());
    }

    @Test
    void retriesThreeTimesThenReleasesCapacity() throws Exception {
        var attempts = new AtomicInteger();
        var exhausted = new CountDownLatch(4);
        var delivered = new CountDownLatch(1);
        try (var queue = new OtpMailQueue((email, purpose, code) -> {
            if (purpose == OtpPurpose.REGISTER) {
                attempts.incrementAndGet();
                exhausted.countDown();
                throw new IllegalStateException("provider unavailable");
            }
            delivered.countDown();
        }, 1, 1)) {
            queue.enqueue("demo@example.invalid", OtpPurpose.REGISTER, "012345");
            assertTrue(exhausted.await(15, TimeUnit.SECONDS));
            for (int i = 0; i < 20 && delivered.getCount() != 0; i++) {
                queue.enqueue("demo@example.invalid", OtpPurpose.RESET_PASSWORD, "123456");
                delivered.await(100, TimeUnit.MILLISECONDS);
            }
            assertEquals(0, delivered.getCount());
            assertEquals(4, attempts.get());
        }
    }

    @Test
    void stoppedQueueDoesNotFailCommittedRequest() {
        var queue = new OtpMailQueue((email, purpose, code) -> fail(), 1, 1);
        queue.close();
        assertDoesNotThrow(() -> queue.enqueue("demo@example.invalid", OtpPurpose.REGISTER, "012345"));
    }
}
