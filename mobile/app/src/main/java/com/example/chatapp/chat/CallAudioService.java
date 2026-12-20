package com.example.chatapp.chat;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.os.IBinder;
import com.example.chatapp.R;
import java.util.UUID;

/** Keeps the existing WebRTC peer audible. Never starts a call or opens another socket. */
public final class CallAudioService extends Service {
    private static final String CHANNEL = "ongoing_voice";
    private static final int NOTICE = 4104;
    private static final String END = "com.example.chatapp.END_VOICE";
    private static final String LEASE = "lease";

    // All entry points run on the main thread. A stale notification cannot end a later call.
    private static ChatCallController owner;
    private static String lease;
    private static PendingIntent returnToCall;
    private static PendingIntent hangUp;
    private String serving;

    static boolean owns(ChatCallController calls) {
        return owner == calls;
    }

    static void begin(ChatActivity host, ChatCallController calls) {
        if (owner != null || host.isFinishing() || host.isDestroyed()) return;
        owner = calls;
        lease = UUID.randomUUID().toString();
        try {
            Intent resume = new Intent(host.getIntent()).setClass(host, host.getClass())
                    .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
            returnToCall = PendingIntent.getActivity(host, NOTICE, resume,
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_CANCEL_CURRENT);
            host.startForegroundService(new Intent(host, CallAudioService.class).putExtra(LEASE, lease));
        } catch (IllegalStateException | SecurityException denied) {
            release();
        }
    }

    static void finish(ChatCallController calls) {
        if (!owns(calls)) return;
        Context app = calls.getApplication();
        release();
        app.stopService(new Intent(app, CallAudioService.class));
    }

    private static void release() {
        owner = null;
        lease = null;
        if (returnToCall != null) returnToCall.cancel();
        returnToCall = null;
        if (hangUp != null) hangUp.cancel();
        hangUp = null;
    }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (owner == null || intent == null || !lease.equals(intent.getStringExtra(LEASE))) {
            if (owner == null) stopSelfResult(startId);
            return START_NOT_STICKY;
        }
        if (END.equals(intent.getAction())) {
            owner.stop(true);
            return START_NOT_STICKY;
        }
        try {
            getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(
                    CHANNEL, getString(R.string.media_voice_call), NotificationManager.IMPORTANCE_LOW));
            hangUp = PendingIntent.getService(this, NOTICE, new Intent(this, CallAudioService.class)
                    .setAction(END).setIdentifier(lease).putExtra(LEASE, lease),
                    PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_ONE_SHOT);
            Notification notification = new Notification.Builder(this, CHANNEL)
                    .setSmallIcon(R.drawable.lucide_phone_incoming)
                    .setContentTitle(getString(R.string.media_voice_call))
                    .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
                    .setContentIntent(returnToCall)
                    .setCategory(Notification.CATEGORY_CALL)
                    .setVisibility(Notification.VISIBILITY_PRIVATE)
                    .setOngoing(true).setOnlyAlertOnce(true)
                    .addAction(new Notification.Action.Builder(null, getString(R.string.chat_call_end), hangUp).build())
                    .build();
            startForeground(NOTICE, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE);
            serving = lease;
        } catch (IllegalStateException | SecurityException denied) {
            ChatCallController calls = owner;
            release();
            stopSelfResult(startId);
            calls.backgroundUnavailable();
        }
        return START_NOT_STICKY;
    }

    @Override public void onDestroy() {
        if (serving != null && serving.equals(lease)) {
            ChatCallController calls = owner;
            release();
            calls.backgroundUnavailable();
        }
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) {
        return null;
    }
}
