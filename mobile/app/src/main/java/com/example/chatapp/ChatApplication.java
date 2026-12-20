package com.example.chatapp;

import android.app.Application;
import com.example.chatapp.auth.LoginIntegration;
import com.example.chatapp.core.navigation.ScreenTransitions;

public final class ChatApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        // Android can recreate LoginActivity directly after killing the process.
        androidx.appcompat.app.AppCompatDelegate.setDefaultNightMode(
                androidx.appcompat.app.AppCompatDelegate.MODE_NIGHT_YES);
        registerActivityLifecycleCallbacks(new ScreenTransitions());
        LoginIntegration.install();
    }
}
