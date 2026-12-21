package com.example.chatapp.core.push;

import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import com.example.chatapp.MainActivity;

/** Only an explicit, immutable notification PendingIntent can enter here from outside the app. */
public final class PushEntryActivity extends MainActivity {
    static Intent intent(Context context, PushEvent event, long accountId, long lifetime) {
        return new Intent(context, PushEntryActivity.class).setAction(OPEN_NOTIFICATIONS)
                .setIdentifier(event.key()).putExtra("owner", accountId)
                .putExtra("room", event.room)
                .putExtra("friendRequest", event.friendRequest())
                .putExtra("conversation", event.conversationId).putExtra("resource", event.id)
                .putExtra("until", System.currentTimeMillis() + lifetime);
    }

    @Override protected void onCreate(Bundle state) {
        if (state == null && OPEN_NOTIFICATIONS.equals(getIntent().getAction())) {
            PushCoordinator.get(this).tapped(getIntent());
        }
        // The normal launcher restores and verifies the login before Chat can consume the target.
        super.onCreate(state);
    }
}
