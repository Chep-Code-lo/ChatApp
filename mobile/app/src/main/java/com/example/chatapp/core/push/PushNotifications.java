package com.example.chatapp.core.push;

import android.Manifest;
import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Person;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.media.AudioAttributes;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import com.example.chatapp.R;
import org.json.JSONObject;

final class PushNotifications implements PushCoordinator.Notices {
    private static final String LEGACY_CALLS = "calls";
    private static final String CALLS = "incoming_calls_ringtone";
    private static final String LEGACY_MESSAGES = "messages";
    private static final String MESSAGES = "messages_heads_up";
    private static final String FRIEND_REQUESTS = "friend_requests";
    private static final String PREFIX = "chatapp.push.";
    private static final int NOTICE = 1;
    private final Context app;
    private final NotificationManager manager;
    private final String messageChannel;
    private final String callChannel;

    PushNotifications(Context app) {
        this.app = app;
        manager = app.getSystemService(NotificationManager.class);
        callChannel = ensureCallChannel();
        messageChannel = ensureMessageChannel();
        manager.createNotificationChannel(new NotificationChannel(FRIEND_REQUESTS,
                app.getString(R.string.group_requests_title), NotificationManager.IMPORTANCE_HIGH));
    }

    private String ensureCallChannel() {
        NotificationChannel legacy = manager.getNotificationChannel(LEGACY_CALLS);
        if (manager.getNotificationChannel(CALLS) == null && !canMigrateCalls(legacy)) return LEGACY_CALLS;
        manager.createNotificationChannel(newCallChannel(app));
        if (legacy != null && canMigrateCalls(legacy)) {
            for (StatusBarNotification active : manager.getActiveNotifications()) {
                if (LEGACY_CALLS.equals(active.getNotification().getChannelId())) return CALLS;
            }
            manager.deleteNotificationChannel(LEGACY_CALLS);
        }
        return CALLS;
    }

    static NotificationChannel newCallChannel(Context context) {
        NotificationChannel channel = new NotificationChannel(CALLS, context.getString(R.string.core_push_calls),
                NotificationManager.IMPORTANCE_HIGH);
        channel.setSound(Settings.System.DEFAULT_RINGTONE_URI, new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build());
        channel.enableVibration(true);
        return channel;
    }

    static boolean canMigrateCalls(NotificationChannel legacy) {
        return unchanged(legacy, LEGACY_CALLS, NotificationManager.IMPORTANCE_HIGH);
    }

    private String ensureMessageChannel() {
        // Android cannot raise an existing channel's importance. Only migrate the original defaults.
        NotificationChannel legacy = manager.getNotificationChannel(LEGACY_MESSAGES);
        boolean migrate = canUseHeadsUpChannel(legacy);
        if (!migrate && manager.getNotificationChannel(MESSAGES) == null) {
            return LEGACY_MESSAGES;
        }
        manager.createNotificationChannel(newMessageChannel(app));
        if (legacy != null && migrate) {
            for (StatusBarNotification active : manager.getActiveNotifications()) {
                if (LEGACY_MESSAGES.equals(active.getNotification().getChannelId())) return MESSAGES;
            }
            manager.deleteNotificationChannel(LEGACY_MESSAGES);
        }
        return MESSAGES;
    }

    static NotificationChannel newMessageChannel(Context context) {
        return new NotificationChannel(MESSAGES, context.getString(R.string.core_push_messages),
                NotificationManager.IMPORTANCE_HIGH);
    }

    static boolean canUseHeadsUpChannel(NotificationChannel legacy) {
        return unchanged(legacy, LEGACY_MESSAGES, NotificationManager.IMPORTANCE_DEFAULT);
    }

    private static boolean unchanged(NotificationChannel legacy, String id, int importance) {
        if (legacy == null) return true;
        NotificationChannel defaults = new NotificationChannel(id, legacy.getName(), importance);
        return legacy.getImportance() == defaults.getImportance()
                && !legacy.hasUserSetImportance() && !legacy.hasUserSetSound()
                && java.util.Objects.equals(legacy.getSound(), defaults.getSound())
                && legacy.getLockscreenVisibility() == defaults.getLockscreenVisibility()
                && legacy.shouldVibrate() == defaults.shouldVibrate()
                && legacy.shouldShowLights() == defaults.shouldShowLights()
                && legacy.canShowBadge() == defaults.canShowBadge()
                && legacy.canBypassDnd() == defaults.canBypassDnd();
    }

    @Override public void requestOnce(Activity activity) {
        if (activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                == PackageManager.PERMISSION_GRANTED) return;
        SharedPreferences preferences = app.getSharedPreferences("push-permission", Context.MODE_PRIVATE);
        if (preferences.getBoolean("asked", false)) return;
        preferences.edit().putBoolean("asked", true).apply();
        activity.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 4104);
    }

    Notification build(PushEvent event, long lifetime, long accountId) {
        return build(event, lifetime, accountId, null);
    }

    private PendingIntent response(Intent open, PushCoordinator.CallAction action) {
        Intent intent = new Intent(open).setIdentifier(open.getIdentifier() + "/" + action.name())
                .putExtra("response", action.name());
        return PendingIntent.getActivity(app, 0, intent,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    Notification build(PushEvent event, long lifetime, long accountId, JSONObject verified) {
        return build(event, lifetime, accountId, verified, true);
    }

    private Notification build(PushEvent event, long lifetime, long accountId, JSONObject verified, boolean callStyle) {
        Intent open = PushEntryActivity.intent(app, event, accountId, lifetime);
        PendingIntent tap = PendingIntent.getActivity(app, 0, open,
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        if (event.friendRequest()) return invitation(tap, lifetime, accountId, verified);
        String generic = app.getString(event.reaction() ? R.string.core_push_reaction : R.string.core_push_message);
        String caller = compact(event.room && verified != null ? verified.opt("title") : event.callerName, 50);
        Notification.Builder builder = new Notification.Builder(app, event.call ? callChannel : messageChannel)
                .setSmallIcon(event.call ? R.drawable.lucide_phone_incoming : R.drawable.lucide_message_circle)
                .setContentTitle(app.getString(event.call ? R.string.chat_call_incoming : R.string.app_name))
                .setContentText(event.call ? caller : generic)
                .setCategory(event.call ? Notification.CATEGORY_CALL : Notification.CATEGORY_MESSAGE)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setTimeoutAfter(lifetime).setOnlyAlertOnce(true).setAutoCancel(!event.call)
                .setOngoing(event.call)
                .setContentIntent(tap);
        if (event.call) {
            Person person = new Person.Builder().setName(caller.isBlank() ? app.getString(R.string.app_name) : caller).build();
            boolean video = event.room && verified != null && "VIDEO".equals(verified.optString("media"));
            PendingIntent decline = response(open, PushCoordinator.CallAction.DECLINE);
            PendingIntent answer = response(open, PushCoordinator.CallAction.ANSWER);
            if (callStyle) {
                // Android controls lock-screen presentation and downgrades denied access to a heads-up.
                // The full-screen intent may open the call sheet, but must never answer the call.
                builder.setFullScreenIntent(tap, true)
                        .setStyle(Notification.CallStyle.forIncomingCall(person, decline, answer).setIsVideo(video));
            } else {
                builder.addAction(new Notification.Action.Builder(null, app.getString(R.string.media_decline_call), decline).build());
                builder.addAction(new Notification.Action.Builder(null, app.getString(R.string.media_accept_call), answer).build());
            }
        }
        if (!event.call && verified != null && NotificationPreviews.enabled(app, accountId)) {
            JSONObject person = event.reaction() ? verified : verified.optJSONObject("sender");
            String name = person == null ? "" : compact(person.opt("displayName"), 50);
            String text = preview(event, verified);
            if (!name.isEmpty()) builder.setContentTitle(name);
            if (!text.isEmpty()) builder.setContentText(text);
            builder.setPublicVersion(new Notification.Builder(app, messageChannel)
                    .setSmallIcon(R.drawable.lucide_message_circle)
                    .setContentTitle(app.getString(R.string.app_name)).setContentText(generic).build());
            builder.getExtras().putLong(NotificationPreviews.OWNER, accountId);
        }
        Notification result = builder.build();
        // Android owns the ringtone, even if the FCM process exits. Cancellation or timeout stops it.
        if (event.call) result.flags |= Notification.FLAG_INSISTENT;
        return result;
    }

    private Notification invitation(PendingIntent tap, long lifetime, long accountId, JSONObject detail) {
        Notification.Builder builder = new Notification.Builder(app, FRIEND_REQUESTS)
                .setSmallIcon(R.drawable.chat_ic_friend_request)
                .setCategory(Notification.CATEGORY_SOCIAL)
                .setContentTitle(app.getString(R.string.app_name))
                .setContentText(app.getString(R.string.group_requests_title))
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setOnlyAlertOnce(true).setAutoCancel(true).setTimeoutAfter(lifetime).setContentIntent(tap);
        JSONObject person = detail == null ? null : detail.optJSONObject("otherUser");
        if (person != null && NotificationPreviews.enabled(app, accountId)) {
            String name = compact(person.opt("displayName"), 50);
            if (!name.isEmpty()) {
                builder.setPublicVersion(new Notification.Builder(app, FRIEND_REQUESTS)
                        .setSmallIcon(R.drawable.chat_ic_friend_request)
                        .setContentTitle(app.getString(R.string.app_name))
                        .setContentText(app.getString(R.string.group_requests_title)).build());
                builder.setContentText(app.getString(R.string.group_request_incoming, name));
                builder.getExtras().putLong(NotificationPreviews.OWNER, accountId);
            }
        }
        return builder.build();
    }

    private String preview(PushEvent event, JSONObject data) {
        if (event.reaction()) {
            String emoji = compact(data.opt("emoji"), 32);
            return emoji.isEmpty() ? "" : app.getString(R.string.core_push_reaction_preview, emoji);
        }
        String text = compact(data.opt("text"), 120);
        if (!text.isEmpty()) return text;
        switch (data.optString("type")) {
            case "IMAGE": return app.getString(R.string.chat_image);
            case "VIDEO": return app.getString(R.string.chat_video);
            case "VOICE": return app.getString(R.string.chat_voice_message);
            case "FILE": return app.getString(R.string.chat_file);
            default: return "";
        }
    }

    private static String compact(Object value, int limit) {
        if (!(value instanceof String)) return "";
        String clean = ((String) value).replaceAll("[\\p{Cc}\\p{Z}\\u202A-\\u202E\\u2066-\\u2069]+", " ").strip();
        return clean.codePointCount(0, clean.length()) <= limit ? clean
                : clean.substring(0, clean.offsetByCodePoints(0, limit)).stripTrailing() + "…";
    }

    @Override public void show(PushEvent event, long lifetime, long accountId, JSONObject verified) {
        if (lifetime <= 0 || app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED || !manager.areNotificationsEnabled()) return;
        try {
            try {
                manager.notify(PREFIX + event.key(), NOTICE, build(event, lifetime, accountId, verified));
            } catch (IllegalArgumentException | SecurityException unsupported) {
                if (event.call) manager.notify(PREFIX + event.key(), NOTICE,
                        build(event, lifetime, accountId, verified, false));
            }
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
