package com.example.chatapp.chat;

import android.view.View;
import android.view.ViewGroup;
import android.view.animation.Animation;
import android.view.inspector.WindowInspector;
import com.example.chatapp.R;

/** Espresso targets physical coordinates. Let the menu settle before injecting a tap. */
final class ChatMenuReady {
    private ChatMenuReady() {}

    static boolean forTouch() {
        for (View window : WindowInspector.getGlobalWindowViews()) {
            ViewGroup row = window.findViewById(R.id.chatReactionChoices);
            if (row == null || !row.isShown() || !row.hasWindowFocus() || !row.isLaidOut()) continue;
            for (int i = 0; i < row.getChildCount(); i++) {
                Animation animation = row.getChildAt(i).getAnimation();
                if (animation != null && !animation.hasEnded()) return false;
            }
            return true;
        }
        return false;
    }
}
