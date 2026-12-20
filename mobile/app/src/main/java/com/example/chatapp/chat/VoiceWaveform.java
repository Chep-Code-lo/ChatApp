package com.example.chatapp.chat;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;
import androidx.appcompat.widget.AppCompatSeekBar;
import com.example.chatapp.R;

/** A seekable waveform. Only sampled levels are shown during recording. */
public final class VoiceWaveform extends AppCompatSeekBar {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density = getResources().getDisplayMetrics().density;
    private final int ink = getContext().getColor(R.color.voice_action);
    private final int track = getContext().getColor(R.color.voice_track);
    private float[] levels;
    private boolean live;

    public VoiceWaveform(Context context, AttributeSet attrs) {
        super(context, attrs);
        setThumb(null);
        setBackground(null);
        setPadding(0, 0, 0, 0);
        setLayoutDirection(LAYOUT_DIRECTION_LTR);
        setMax(1);
    }

    void levels(float[] samples, boolean recording) {
        levels = samples;
        live = recording;
        invalidate();
    }

    @Override protected synchronized void onDraw(Canvas canvas) {
        int bars = Math.max(1, (int) (getWidth() / (5 * density)));
        float step = getWidth() / (float) bars;
        float radius = Math.min(1.55f * density, step * .35f);
        float center = getHeight() / 2f;
        float fraction = getProgress() / (float) Math.max(1, getMax());
        for (int i = 0; i < bars; i++) {
            float level = 0;
            if (levels != null && levels.length > 0) {
                int from = i * levels.length / bars;
                int end = Math.max(from + 1, (i + 1) * levels.length / bars);
                for (int j = from; j < end; j++) level = Math.max(level, levels[j]);
            } else if (!live) {
                // Neutral placeholder until the user requests the audio.
                level = .18f + .38f * Math.abs((float) (Math.sin(i * 1.7) * Math.cos(i * .31)));
            }
            float x = step * (i + .5f);
            float height = radius + level * (center * .8f - radius);
            paint.setColor(live || i < fraction * bars ? ink : track);
            canvas.drawRoundRect(x - radius, center - height, x + radius, center + height, radius, radius, paint);
        }
    }
}
