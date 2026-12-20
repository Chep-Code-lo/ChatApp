package com.example.chatapp.chat;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import java.util.Locale;

/** Fallback for absent or inaccessible profile pictures. */
final class InitialsDrawable extends Drawable {
    private static final int[] COLORS = {
            0xff355653, 0xff614558, 0xff4e496a, 0xff485a30, 0xff70513a, 0xff374e6b
    };
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final String initial;
    private final int background;

    InitialsDrawable(String name) {
        String trimmed = name.strip();
        initial = trimmed.isEmpty() ? "" : trimmed.substring(0, trimmed.offsetByCodePoints(0, 1))
                .toUpperCase(Locale.getDefault());
        background = COLORS[Math.floorMod(name.hashCode(), COLORS.length)];
        paint.setTextAlign(Paint.Align.CENTER);
        paint.setTypeface(Typeface.DEFAULT_BOLD);
    }

    @Override public void draw(Canvas canvas) {
        Rect bounds = getBounds();
        float radius = Math.min(bounds.width(), bounds.height()) / 2f;
        paint.setColor(background);
        canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), radius, paint);
        paint.setColor(0xfff6f8f9);
        paint.setTextSize(radius * .83f);
        canvas.drawText(initial, bounds.exactCenterX(),
                bounds.exactCenterY() - (paint.ascent() + paint.descent()) / 2f, paint);
    }

    @Override public void setAlpha(int alpha) { paint.setAlpha(alpha); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
