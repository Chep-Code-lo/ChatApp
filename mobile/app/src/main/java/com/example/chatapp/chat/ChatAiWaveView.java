package com.example.chatapp.chat;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;
import android.view.animation.LinearInterpolator;
import com.example.chatapp.R;

/** Indeterminate activity indicator for the assistant. The timer remains visible with motion disabled. */
public final class ChatAiWaveView extends View {
    private static final double TURN = Math.PI * 2;
    private static final int STEPS = 128;
    private final Path wave = new Path();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final ValueAnimator motion = ValueAnimator.ofFloat(0f, 1f);
    private final float dp;
    private float span;

    public ChatAiWaveView(Context context, AttributeSet attrs) {
        super(context, attrs);
        dp = getResources().getDisplayMetrics().density;
        paint.setStrokeCap(Paint.Cap.ROUND);
        motion.setInterpolator(new LinearInterpolator());
        motion.setDuration(2600);
        motion.setRepeatCount(ValueAnimator.INFINITE);
        motion.addUpdateListener(animation -> invalidate());
    }

    @Override public void onVisibilityAggregated(boolean visible) {
        super.onVisibilityAggregated(visible);
        if (visible && ValueAnimator.areAnimatorsEnabled()) {
            if (!motion.isStarted()) motion.start();
        } else motion.cancel();
    }

    @Override protected void onDetachedFromWindow() {
        motion.cancel();
        super.onDetachedFromWindow();
    }

    @Override protected void onSizeChanged(int w, int h, int oldWidth, int oldHeight) {
        span = Math.min(w, 300 * dp);
        if (span <= 0) return;
        int accent = getContext().getColor(R.color.luma_accent_text);
        int mint = getContext().getColor(R.color.ai_wave_mint);
        paint.setShader(new LinearGradient(0, 0, span, 0,
                new int[]{accent & 0xffffff, accent, mint, accent, accent & 0xffffff},
                new float[]{0, .26f, .5f, .74f, 1}, Shader.TileMode.CLAMP));
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        float half = getHeight() / 2f;
        canvas.translate((getWidth() - span) / 2f, half);
        double phase = TURN * motion.getAnimatedFraction();
        // Different speeds and directions keep the three curves moving through one another.
        trace(canvas, half * .52f, 2.1, phase + 2.2, 1.2f, 110);
        trace(canvas, half * .73f, 2.6, -phase + 1.2, 1.6f, 170);
        trace(canvas, half * .88f, 2.25, -2 * phase, 2.2f, 255);
    }

    private void trace(Canvas canvas, float height, double cycles, double phase, float stroke, int alpha) {
        wave.rewind();
        wave.moveTo(0, 0);
        for (int i = 1; i <= STEPS; i++) {
            float x = i / (float) STEPS;
            double envelope = Math.sin(Math.PI * x);
            double angle = TURN * cycles * x + phase;
            double y = envelope * envelope * (.78 * Math.sin(angle) + .22 * Math.sin(2 * angle - phase));
            wave.lineTo(x * span, (float) (height * y));
        }
        paint.setStyle(Paint.Style.FILL);
        paint.setAlpha(alpha / 9);
        canvas.drawPath(wave, paint);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(stroke * dp);
        paint.setAlpha(alpha);
        canvas.drawPath(wave, paint);
    }
}
