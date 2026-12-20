package com.example.chatapp.core.push;

import android.app.NotificationManager;
import android.content.Context;
import android.service.notification.StatusBarNotification;

/** Local to one account on this installation. No message content is stored here. */
public final class NotificationPreviews {
    private static final String STORE = "notification-previews";
    static final String OWNER = "com.example.chatapp.previewOwner";

    private NotificationPreviews() {}

    public static boolean enabled(Context context, long account) {
        return account > 0 && context.getSharedPreferences(STORE, Context.MODE_PRIVATE)
                .getBoolean(Long.toString(account), false);
    }

    public static void setEnabled(Context context, long account, boolean enabled) {
        if (account <= 0) return;
        context.getSharedPreferences(STORE, Context.MODE_PRIVATE).edit()
                .putBoolean(Long.toString(account), enabled).apply();
        if (enabled) return;
        // Remove previews already visible in the shade, leaving calls and generic notices intact.
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        for (StatusBarNotification active : manager.getActiveNotifications()) {
            if (active.getNotification().extras.getLong(OWNER) == account) {
                manager.cancel(active.getTag(), active.getId());
            }
        }
    }
}
