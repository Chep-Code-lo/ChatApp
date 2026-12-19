package com.example.chatapp.core.push;

import androidx.annotation.NonNull;
import com.google.firebase.messaging.FirebaseMessagingService;
import com.google.firebase.messaging.RemoteMessage;

/** Firebase invokes these callbacks on a worker, including after a cold process start. */
public final class ChatMessagingService extends FirebaseMessagingService {
    @Override public void onNewToken(@NonNull String token) {
        PushCoordinator.get(this).newToken(token);
    }

    @Override public void onMessageReceived(@NonNull RemoteMessage message) {
        PushEvent event = PushEvent.parse(message.getData());
        if (event != null) PushCoordinator.get(this).receive(event);
    }
}
