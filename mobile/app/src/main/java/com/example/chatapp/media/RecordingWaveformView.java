package com.example.chatapp.media;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import android.view.View;
import com.example.chatapp.R;
import java.util.Arrays;

/** Displays recent microphone peaks. The recording owner controls sampling and the mic. */
public final class RecordingWaveformView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float[] levels = new float[256];
    private final float density;
    private final int signalColor;
    private final int idleColor;
    private int next;

    public RecordingWaveformView(Context context) {
        this(context, null);
    }

    public RecordingWaveformView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public RecordingWaveformView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        density = getResources().getDisplayMetrics().density;
        signalColor = context.getColor(R.color.luma_accent_text);
        idleColor = context.getColor(R.color.luma_outline);
    }

    /** Append one MediaRecorder.getMaxAmplitude() reading on the UI thread. */
    public void addAmplitude(int peak) {
        int clamped = Math.max(0, Math.min(Short.MAX_VALUE, peak));
        levels[next] = (float) Math.sqrt(clamped / (float) Short.MAX_VALUE);
        next = (next + 1) % levels.length;
        invalidate();
    }

    public void clear() {
        Arrays.fill(levels, 0f);
        next = 0;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int width = getWidth() - getPaddingLeft() - getPaddingRight();
        int height = getHeight() - getPaddingTop() - getPaddingBottom();
        if (width <= 0 || height <= 0) return;

        int count = Math.min(levels.length, Math.max(1, (int) (width / (6f * density))));
        float step = (float) width / count;
        float radius = Math.min(3f * density, Math.min(step, height)) / 2f;
        float centerY = getPaddingTop() + height / 2f;
        int first = next + levels.length - count;
        for (int i = 0; i < count; i++) {
            float level = levels[(first + i) % levels.length];
            float x = getPaddingLeft() + (i + 0.5f) * step;
            float halfHeight = radius + level * (height / 2f - radius);
            paint.setColor(level > 0f ? signalColor : idleColor);
            canvas.drawRoundRect(x - radius, centerY - halfHeight, x + radius, centerY + halfHeight,
                    radius, radius, paint);
        }
    }
}
