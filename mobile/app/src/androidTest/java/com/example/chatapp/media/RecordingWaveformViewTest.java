package com.example.chatapp.media;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.view.ContextThemeWrapper;
import android.view.LayoutInflater;
import android.view.View;
import android.widget.FrameLayout;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.example.chatapp.R;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class RecordingWaveformViewTest {
    @Test
    public void recordingLayoutsShowOnlySuppliedPeaksAndClearBetweenRecordings() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            checkLayout(Configuration.ORIENTATION_PORTRAIT, Configuration.UI_MODE_NIGHT_NO, 58);
            checkLayout(Configuration.ORIENTATION_LANDSCAPE, Configuration.UI_MODE_NIGHT_YES, 40);
        });
    }

    private static void checkLayout(int orientation, int nightMode, int heightDp) {
        Context app = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Configuration config = new Configuration(app.getResources().getConfiguration());
        config.orientation = orientation;
        config.uiMode = (config.uiMode & ~Configuration.UI_MODE_NIGHT_MASK) | nightMode;
        Context context = new ContextThemeWrapper(app.createConfigurationContext(config), R.style.Theme_ChatApp);
        View dialog = LayoutInflater.from(context).inflate(R.layout.media_dialog_record, new FrameLayout(context), false);
        RecordingWaveformView wave = dialog.findViewById(R.id.mediaRecordWaveform);
        float density = context.getResources().getDisplayMetrics().density;
        int height = Math.round(heightDp * density);
        assertEquals(height, wave.getLayoutParams().height);
        wave.layout(0, 0, Math.round(180 * density), height);

        Bitmap idle = render(wave);
        wave.addAmplitude(-1);
        assertTrue(idle.sameAs(render(wave)));
        wave.addAmplitude(Short.MAX_VALUE);
        Bitmap peak = render(wave);
        assertFalse(idle.sameAs(peak));
        wave.addAmplitude(0);
        assertFalse(peak.sameAs(render(wave)));
        wave.clear();
        assertTrue(idle.sameAs(render(wave)));
        wave.addAmplitude(Integer.MAX_VALUE);
        assertTrue(peak.sameAs(render(wave)));
    }

    private static Bitmap render(View view) {
        Bitmap bitmap = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(bitmap));
        return bitmap;
    }
}
