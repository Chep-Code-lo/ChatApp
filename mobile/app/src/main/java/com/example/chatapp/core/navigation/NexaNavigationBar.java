package com.example.chatapp.core.navigation;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AnimationUtils;
import android.widget.LinearLayout;
import androidx.core.view.OneShotPreDrawListener;
import com.example.chatapp.R;

/** Move a single pill between icon centres without changing tab layout or hit areas. */
public final class NexaNavigationBar extends LinearLayout {
    public static final String FROM_TAB = "com.example.chatapp.from_tab";
    private final Paint tint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float halfWidth, radius;
    private final ValueAnimator travel = ValueAnimator.ofFloat(0f, 1f);
    private View selected, previous;
    private float fraction = 1f;

    public NexaNavigationBar(Context context, AttributeSet attrs) {
        super(context, attrs);
        tint.setColor(context.getColor(R.color.luma_tint));
        halfWidth = getResources().getDimension(R.dimen.luma_space_xl);
        radius = getResources().getDimension(R.dimen.luma_space_lg);
        travel.setDuration(335);
        travel.setInterpolator(AnimationUtils.loadInterpolator(context, R.interpolator.nexa_arrive));
        travel.addUpdateListener(animation -> {
            fraction = (float) animation.getAnimatedValue();
            invalidate();
        });
    }

    public int selectedId() {
        return selected == null ? NO_ID : selected.getId();
    }

    public void selectFrom(int sourceId) {
        travel.cancel();
        previous = null;
        selected = null;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.isSelected()) selected = child;
            if (child.getId() == sourceId) previous = child;
        }
        fraction = 1f;
        if (selected != null && previous != null && previous != selected && ValueAnimator.areAnimatorsEnabled()) {
            fraction = 0f;
            OneShotPreDrawListener.add(this, () -> {
                if (fraction == 0f && !travel.isStarted()) travel.start();
            });
        }
        invalidate();
    }

    private static float center(View tab) {
        return (tab.getLeft() + tab.getRight()) * 0.5f;
    }

    @Override protected void dispatchDraw(Canvas canvas) {
        if (selected instanceof ViewGroup) {
            float target = center(selected);
            float start = previous == null ? target : center(previous);
            float x = start + (target - start) * fraction;
            View icon = ((ViewGroup) selected).getChildAt(0);
            float y = selected.getTop() + (icon.getTop() + icon.getBottom()) * 0.5f;
            float width = halfWidth * (1f + fraction * (1f - fraction));
            canvas.drawRoundRect(x - width, y - radius, x + width, y + radius, radius, radius, tint);
        }
        super.dispatchDraw(canvas);
    }

    @Override protected void onDetachedFromWindow() {
        travel.cancel();
        fraction = 1f;
        super.onDetachedFromWindow();
    }
}
