package com.example.chatapp.chat;

import android.animation.ValueAnimator;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AlphaAnimation;
import android.view.animation.Animation;
import android.view.animation.AnimationSet;
import android.view.animation.AnimationUtils;
import android.view.animation.OvershootInterpolator;
import android.view.animation.ScaleAnimation;
import android.view.animation.TranslateAnimation;
import androidx.core.view.OneShotPreDrawListener;
import androidx.recyclerview.widget.RecyclerView;
import com.example.chatapp.R;

/** Short, event-driven drawing effects. These never change layout or own adapter state. */
final class ChatMotion {
    private ChatMotion() {}

    private static boolean enabled() {
        return ValueAnimator.areAnimatorsEnabled();
    }

    static void reveal(View view) {
        if (enabled()) rise(view, 0, 0.98f, 0.5f);
    }

    static void stagger(ViewGroup group) {
        if (!enabled()) return;
        OneShotPreDrawListener.add(group, () -> {
            if (!group.isShown() || !enabled()) return;
            int count = Math.min(6, group.getChildCount());
            for (int i = 0; i < count; i++) {
                View child = group.getChildAt(i);
                if (child.isShown()) rise(child, i * 26, 0.78f, 0.5f);
            }
        });
    }

    static void firstRows(RecyclerView list) {
        if (!enabled()) return;
        OneShotPreDrawListener.add(list, () -> {
            if (!enabled() || !list.isShown() || list.getScrollState() != RecyclerView.SCROLL_STATE_IDLE) return;
            int count = Math.min(6, list.getChildCount());
            for (int i = 0; i < count; i++) {
                rise(list.getChildAt(i), i * 22, 1f, 0.5f);
            }
        });
    }

    static void message(RecyclerView list, long id, boolean mine) {
        if (!enabled() || id == RecyclerView.NO_ID) return;
        OneShotPreDrawListener.add(list, () -> {
            if (!enabled() || !list.isShown() || list.getScrollState() != RecyclerView.SCROLL_STATE_IDLE) return;
            RecyclerView.ViewHolder holder = list.findViewHolderForItemId(id);
            if (!(holder instanceof MessageAdapter.Holder)) return;
            View cluster = ((MessageAdapter.Holder) holder).cluster;
            if (cluster == null || !cluster.isShown()) return;
            boolean right = mine != (list.getLayoutDirection() == View.LAYOUT_DIRECTION_RTL);
            rise(cluster, 0, 0.92f, right ? 1f : 0f);
        });
    }

    static void pop(View view) {
        if (!enabled()) return;
        ScaleAnimation scale = scale(0.78f, 0.5f, 0.5f);
        scale.setDuration(265);
        scale.setInterpolator(new OvershootInterpolator(1.8f));
        view.startAnimation(scale);
    }

    private static void rise(View view, int delay, float fromScale, float pivot) {
        AnimationSet set = new AnimationSet(true);
        int offset = view.getResources().getDimensionPixelSize(R.dimen.luma_space_md);
        set.addAnimation(new TranslateAnimation(0, 0, offset, 0));
        set.addAnimation(new AlphaAnimation(0.25f, 1f));
        if (fromScale < 1f) set.addAnimation(scale(fromScale, pivot, 1f));
        set.setDuration(235);
        set.setStartOffset(delay);
        set.setInterpolator(AnimationUtils.loadInterpolator(view.getContext(), R.interpolator.nexa_arrive));
        view.startAnimation(set);
    }

    private static ScaleAnimation scale(float from, float x, float y) {
        return new ScaleAnimation(from, 1f, from, 1f,
                Animation.RELATIVE_TO_SELF, x, Animation.RELATIVE_TO_SELF, y);
    }
}
