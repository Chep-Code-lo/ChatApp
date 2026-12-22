package com.example.chatapp.core.push;

import android.os.Handler;
import com.example.chatapp.core.storage.AuthSessionManager;
import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.json.JSONException;
import org.json.JSONObject;

/** Resolve FCM hints against the current account before posting anything to the main thread. */
final class PushVerifier {
    interface Delivery {
        void accept(AuthSessionManager.Handle owner, PushEvent event, JSONObject detail, JSONObject verified);
    }

    private final Handler main;
    private final AuthSessionManager sessions;
    private final PushApi api;
    private final BooleanSupplier signedOut;
    private final Delivery delivery;
    private final ThreadPoolExecutor lookups = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16), new ThreadPoolExecutor.DiscardOldestPolicy());

    PushVerifier(Handler main, AuthSessionManager sessions, PushApi api, BooleanSupplier signedOut, Delivery delivery) {
        this.main = main;
        this.sessions = sessions;
        this.api = api;
        this.signedOut = signedOut;
        this.delivery = delivery;
    }

    void clear() { lookups.getQueue().clear(); }

    void lookup(AuthSessionManager.Handle owner, PushEvent event) {
        lookups.execute(() -> verify(owner, event, false));
    }

    @androidx.annotation.WorkerThread
    void receive(PushEvent event) {
        if (signedOut.getAsBoolean()) return;
        try {
            AuthSessionManager.Handle owner = sessions.restore();
            if (owner == null || signedOut.getAsBoolean()) return;
            verify(owner, event, true);
        } catch (IOException | SecurityException unavailable) {
            // No active session to verify the hint.
        }
    }

    private void verify(AuthSessionManager.Handle owner, PushEvent event, boolean fromFcm) {
        if (signedOut.getAsBoolean() || owner != sessions.currentHandle() || event.actor == owner.accountId) return;
        try {
            JSONObject detail = event.friendRequest() ? api.invitation(owner, event)
                    : event.room ? api.room(owner, event.id)
                    : event.call ? api.call(owner, event.id) : api.message(owner, event.id);
            if (event.reaction() && event.verifiedLifetime(detail, owner.accountId, Instant.now()) == 0) return;
            JSONObject verified = event.reaction() ? api.reaction(owner, event) : detail;
            if (verified == null && !event.friendRequest()) return;
            // Finish posting before the FCM service exits on a cold start.
            CountDownLatch posted = fromFcm ? new CountDownLatch(1) : null;
            main.post(() -> {
                try {
                    if (!signedOut.getAsBoolean() && sessions.currentHandle() == owner && owner.get() != null) {
                        delivery.accept(owner, event, detail, verified);
                    }
                } finally {
                    if (posted != null) posted.countDown();
                }
            });
            if (posted != null) posted.await(2, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (IOException | JSONException | IllegalArgumentException unavailable) {
            // Push is only a hint. Do not show unverified data or replay a failed request.
        }
    }
}
