package com.example.chatapp.core.navigation;

import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Application;
import android.os.Build;
import android.os.Bundle;
import com.example.chatapp.MainActivity;
import com.example.chatapp.R;
import com.example.chatapp.auth.ProfileActivity;
import com.example.chatapp.chat.CallsActivity;
import com.example.chatapp.chat.ChatListActivity;
import com.example.chatapp.chat.ChatSearchActivity;
import com.example.chatapp.group.GroupListActivity;

/** Keep the back stack, IME and predictive back gesture under Android's control. */
public final class ScreenTransitions implements Application.ActivityLifecycleCallbacks {
    @Override public void onActivityCreated(Activity screen, Bundle state) {
        configure(screen);
    }

    @Override public void onActivityPaused(Activity screen) {
        // Android 13 applies the override to a single transition at a time.
        if (Build.VERSION.SDK_INT < 34 && screen.isFinishing()) configure(screen);
    }

    private static void configure(Activity screen) {
        if (screen instanceof MainActivity) return; // Launcher and notification trampoline.
        if (!ValueAnimator.areAnimatorsEnabled()) {
            pair(screen, 0, 0, 0, 0);
        } else if (screen instanceof CallsActivity || screen instanceof ChatListActivity
                || screen instanceof GroupListActivity || screen instanceof ProfileActivity) {
            pair(screen, R.anim.nexa_fade_in, R.anim.nexa_fade_out,
                    R.anim.nexa_fade_in, R.anim.nexa_fade_out);
        } else if (screen instanceof ChatSearchActivity) {
            pair(screen, R.anim.nexa_sheet_in, R.anim.nexa_recede,
                    R.anim.nexa_return, R.anim.nexa_sheet_out);
        } else {
            pair(screen, R.anim.nexa_open, R.anim.nexa_recede,
                    R.anim.nexa_return, R.anim.nexa_close);
        }
    }

    private static void pair(Activity screen, int enter, int exit, int reveal, int dismiss) {
        if (Build.VERSION.SDK_INT < 34) {
            if (screen.isFinishing()) screen.overridePendingTransition(reveal, dismiss);
            else screen.overridePendingTransition(enter, exit);
            return;
        }
        screen.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_OPEN, enter, exit);
        screen.overrideActivityTransition(Activity.OVERRIDE_TRANSITION_CLOSE, reveal, dismiss);
    }

    @Override public void onActivityStarted(Activity activity) {}
    @Override public void onActivityResumed(Activity activity) {}
    @Override public void onActivityStopped(Activity activity) {}
    @Override public void onActivitySaveInstanceState(Activity activity, Bundle out) {}
    @Override public void onActivityDestroyed(Activity activity) {}
}
