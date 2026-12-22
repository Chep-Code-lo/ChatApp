package com.example.chatapp.common.push;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.*;

import com.example.chatapp.common.push.FcmClient.Outcome;
import com.example.chatapp.common.push.FcmClient.Result;
import com.example.chatapp.common.push.PushHandler.Channel;
import com.example.chatapp.common.push.PushHandler.Delivery;
import com.example.chatapp.common.push.PushHandler.Notice;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PushDispatcherTest extends PushFixture {
    private final PushHandler handler = mock(PushHandler.class);
    private final Notice notice = new Notice(Channel.CHAT, Map.of("messageId", "42"), List.of(5L), "");

    private void route(List<String> targets) {
        when(handler.channel()).thenReturn(notice.channel());
        when(handler.resolve(notice)).thenReturn(new Delivery(targets, notice.data(), "HIGH"));
        start(handler);
    }

    private void flush() {
        await().atMost(Duration.ofSeconds(6)).until(() -> {
            dispatcher.drain();
            return queue.size() == 0;
        });
    }

    @Test void restartRetriesOnlyFailedDevicesAndRechecksTheirEligibility() throws Exception {
        route(List.of("first-device", "retry-device", "revoked-device"));
        when(fcm.send(eq("retry-device"), anyMap(), anyMap()))
                .thenThrow(new IOException()).thenReturn(new Result(Outcome.SENT, 0));
        when(fcm.send(eq("revoked-device"), anyMap(), anyMap())).thenReturn(new Result(Outcome.TRANSIENT, 0));
        queue.offer(notice);
        dispatcher.drain();
        await().until(() -> {
            var job = queue.poll(Long.MAX_VALUE, false);
            if (job == null) return false;
            queue.release(job);
            return job.attempts() == 1;
        });
        closeQueue();
        try (var entries = Files.newDirectoryStream(root.resolve(".push"), "*.json")) {
            assertThat(Files.readString(entries.iterator().next())).doesNotContain("-device");
        }
        reopen();
        route(List.of("first-device", "retry-device", "new-device"));
        flush();
        verify(fcm).send(eq("first-device"), anyMap(), anyMap());
        verify(fcm, times(2)).send(eq("retry-device"), anyMap(), anyMap());
        verify(fcm).send(eq("revoked-device"), anyMap(), anyMap());
        verify(fcm, never()).send(eq("new-device"), anyMap(), anyMap());
        verify(handler, times(2)).resolve(notice);
    }

    @Test void permanentErrorsNeverRetryOrRemoveOtherTokens() throws Exception {
        route(List.of("gone", "bad", "denied"));
        when(fcm.send(eq("gone"), anyMap(), anyMap())).thenReturn(new Result(Outcome.UNREGISTERED, 0));
        when(fcm.send(eq("bad"), anyMap(), anyMap())).thenReturn(new Result(Outcome.INVALID, 0));
        when(fcm.send(eq("denied"), anyMap(), anyMap())).thenReturn(new Result(Outcome.FORBIDDEN, 0));
        queue.offer(notice);
        flush();
        verify(devices).deleteUnregisteredToken("gone");
        verifyNoMoreInteractions(devices);
        verify(fcm, times(3)).send(anyString(), anyMap(), anyMap());
    }

    @Test void senderConcurrencyIsBoundedAndBusyDispatchDoesNotLoseJobs() throws Exception {
        route(List.of("a", "b", "c", "d"));
        var active = new AtomicInteger();
        var peak = new AtomicInteger();
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        when(fcm.send(anyString(), anyMap(), anyMap())).thenAnswer(call -> {
            peak.accumulateAndGet(active.incrementAndGet(), Math::max);
            entered.countDown();
            release.await(3, TimeUnit.SECONDS);
            active.decrementAndGet();
            return new Result(Outcome.SENT, 0);
        });
        for (int i = 0; i < 5; i++) queue.offer(notice);
        dispatcher.drain();
        assertThat(entered.await(2, TimeUnit.SECONDS)).isTrue();
        dispatcher.drain();
        release.countDown();
        flush();
        assertThat(peak.get()).isEqualTo(2);
        verify(fcm, times(20)).send(anyString(), anyMap(), anyMap());
    }

    @Test void callsCanRingWhileAllChatSendersAreBusy() throws Exception {
        var calls = mock(PushHandler.class);
        Notice ring = new Notice(Channel.CALL, Map.of("callId", "15"), List.of(2L), "RINGING");
        when(calls.channel()).thenReturn(Channel.CALL);
        when(calls.resolve(ring)).thenReturn(new Delivery(List.of("ring"), ring.data(), "HIGH"));
        when(handler.channel()).thenReturn(Channel.CHAT);
        when(handler.resolve(notice)).thenReturn(new Delivery(List.of("a", "b"), notice.data(), "HIGH"));
        dispatcher = new PushDispatcher(queue, fcm, devices, config, List.of(handler, calls));
        var busy = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        when(fcm.send(anyString(), eq(notice.data()), anyMap())).thenAnswer(call -> {
            busy.countDown();
            release.await(5, TimeUnit.SECONDS);
            return new Result(Outcome.SENT, 0);
        });
        try {
            queue.offer(notice);
            dispatcher.drain();
            assertThat(busy.await(2, TimeUnit.SECONDS)).isTrue();
            queue.offer(ring);
            dispatcher.drain();
            verify(fcm, timeout(2000)).send(eq("ring"), eq(ring.data()), anyMap());
        } finally {
            release.countDown();
        }
        flush();
    }

    @Test void cannotSchedulePastExpiry() throws Exception {
        route(List.of("busy"));
        when(fcm.send(anyString(), anyMap(), anyMap())).thenReturn(new Result(Outcome.QUOTA, 4000));
        queue.offer(notice);
        flush();
        verify(fcm).send(anyString(), anyMap(), anyMap());
        assertThat(queue.expired.sum()).isOne();
    }
}
