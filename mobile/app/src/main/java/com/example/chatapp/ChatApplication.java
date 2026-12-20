package com.example.chatapp;

import android.app.Application;
import com.example.chatapp.auth.LoginIntegration;

public final class ChatApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        // Android can recreate LoginActivity directly after killing the process.
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES);
        LoginIntegration.install();
    }
}
