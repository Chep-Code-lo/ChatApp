package com.example.chatapp.core.push;

import android.os.Handler;
import com.example.chatapp.core.storage.AuthSessionManager;
import com.google.firebase.messaging.FirebaseMessaging;
import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.json.JSONException;

/** Serializes token updates and invalidates delayed retries when the login changes. */
final class PushRegistration {
    private final Handler main;
    private final AuthSessionManager sessions;
    private final BooleanSupplier signedOut;
    private final DeviceRegistration device;
    private final ThreadPoolExecutor uploads = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1), new ThreadPoolExecutor.DiscardOldestPolicy());
    private final AtomicLong tokenVersion = new AtomicLong();

    PushRegistration(Handler main, AuthSessionManager sessions, DeviceRegistration device, BooleanSupplier signedOut) {
        this.main = main;
        this.sessions = sessions;
        this.device = device;
        this.signedOut = signedOut;
    }

    void invalidate() { tokenVersion.incrementAndGet(); }
    void forget() { uploads.execute(device::forget); }
    void refresh(AuthSessionManager.Handle owner) { fetchToken(owner, tokenVersion.incrementAndGet(), 0); }

    private boolean current(AuthSessionManager.Handle owner, long version) {
        return !signedOut.getAsBoolean() && version == tokenVersion.get() && sessions.currentHandle() == owner && owner.get() != null;
    }

    private void fetchToken(AuthSessionManager.Handle owner, long version, int attempt) {
        if (!current(owner, version)) return;
        // The SDK also retains a token received before login. Never persist it in app preferences.
        FirebaseMessaging.getInstance().getToken().addOnCompleteListener(task -> {
            if (!current(owner, version)) return;
            if (task.isSuccessful()) uploads.execute(() -> register(owner, task.getResult(), version, attempt));
            else retryRegistration(owner, version, attempt, 0);
        });
    }

    private void retryRegistration(AuthSessionManager.Handle owner, long version, int attempt, long retryAfter) {
        if (attempt >= 2 || !current(owner, version)) return;
        // Leave longer outages to the next foreground session instead of retaining a stale login.
        if (retryAfter > 300_000L) return;
        main.postDelayed(() -> fetchToken(owner, version, attempt + 1), Math.max(retryAfter, attempt == 0 ? 3000 : 15000));
    }

    void newToken(String token) {
        long version = tokenVersion.incrementAndGet();
        if (signedOut.getAsBoolean()) return;
        try {
            AuthSessionManager.Handle owner = sessions.restore();
            if (owner != null) register(owner, token, version, 0);
        } catch (IOException | SecurityException unavailable) {
            // The next verified foreground session will request the current token again.
        }
    }

    private void register(AuthSessionManager.Handle owner, String token, long version, int attempt) {
        try {
            device.sync(owner, token, () -> current(owner, version));
        } catch (PushApi.HttpFailure failure) {
            if (failure.retryable()) retryRegistration(owner, version, attempt, failure.retryAfterMillis);
        } catch (java.net.ProtocolException invalid) {
            android.util.Log.w("PushRegistration", "Invalid registration request");
        } catch (IOException unavailable) {
            retryRegistration(owner, version, attempt, 0);
        } catch (JSONException | IllegalArgumentException invalid) {
            android.util.Log.w("PushRegistration", "Invalid device registration data");
        }
    }
}
