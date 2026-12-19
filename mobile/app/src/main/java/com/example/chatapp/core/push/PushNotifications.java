package com.example.chatapp.core.push;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.service.notification.StatusBarNotification;
import com.example.chatapp.MainActivity;
import com.example.chatapp.R;

final class PushNotifications implements PushCoordinator.Notices {
    private static final String CALLS = "calls";
    private static final String MESSAGES = "messages";
    private static final String PREFIX = "chatapp.push.";
    private static final int NOTICE = 1;
    private final Context app;
    private final NotificationManager manager;

    PushNotifications(Context app) {
        this.app = app;
        manager = app.getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CALLS,
                app.getString(R.string.core_push_calls), NotificationManager.IMPORTANCE_HIGH));
        manager.createNotificationChannel(new NotificationChannel(MESSAGES,
                app.getString(R.string.core_push_messages), NotificationManager.IMPORTANCE_DEFAULT));
    }

    @Override public void requestOnce(Activity activity) {
        if (activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) return;
        SharedPreferences preferences = app.getSharedPreferences("push-permission", Context.MODE_PRIVATE);
        if (preferences.getBoolean("asked", false)) return;
        preferences.edit().putBoolean("asked", true).apply();
        activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 4104);
    }

    Notification build(PushEvent event, long lifetime) {
        // No account, tokens or untrusted navigation targets in the intent.
        Intent open = new Intent(app, MainActivity.class).setAction(MainActivity.OPEN_NOTIFICATIONS);
        PendingIntent tap = PendingIntent.getActivity(app, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        return new Notification.Builder(app, event.call ? CALLS : MESSAGES)
                .setSmallIcon(event.call ? R.drawable.lucide_phone_incoming : R.drawable.lucide_message_circle)
                .setContentTitle(app.getString(event.call ? R.string.chat_call_incoming : R.string.app_name))
                .setContentText(event.call ? event.callerName : app.getString(R.string.core_push_message))
                .setCategory(event.call ? Notification.CATEGORY_CALL : Notification.CATEGORY_MESSAGE)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setTimeoutAfter(lifetime).setOnlyAlertOnce(true).setAutoCancel(true)
                .setContentIntent(tap).build();
    }

    @Override public void show(PushEvent event, long lifetime) {
        if (lifetime <= 0 || app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED || !manager.areNotificationsEnabled()) return;
        try {
            manager.notify(PREFIX + event.key(), NOTICE, build(event, lifetime));
        } catch (SecurityException permissionChanged) {
            // Notification access may have been revoked between checking and posting.
        }
    }

    @Override public void cancel(String key) {
        manager.cancel(PREFIX + key, NOTICE);
    }

    @Override public void clear() {
        for (StatusBarNotification notice : manager.getActiveNotifications()) {
            String tag = notice.getTag();
            if (tag != null && tag.startsWith(PREFIX)) manager.cancel(tag, notice.getId());
        }
    }
}
