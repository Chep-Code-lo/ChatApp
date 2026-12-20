package com.example.chatapp.chat;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.view.View;
import android.widget.ImageView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;
import com.example.chatapp.R;
import java.io.File;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import okhttp3.Call;

/** One audio focus owner for draft preview and all voice rows in this conversation. */
final class VoicePlayback implements AutoCloseable {
    private final Context context;
    private final Handler main;
    private final ExecutorService decoder;
    private final AudioManager audio;
    private final AudioAttributes attributes = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    private final AudioFocusRequest focus;
    private final VoiceDownload download = new VoiceDownload();
    private MediaPlayer player;
    private View root;
    private VoiceWaveform wave;
    private TextView clock;
    private boolean prepared;
    private Future<?> analysis;

    VoicePlayback(Context context, Handler main, ExecutorService decoder) {
        this.context = context;
        this.main = new Handler(main.getLooper());
        this.decoder = decoder;
        audio = context.getSystemService(AudioManager.class);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes).setOnAudioFocusChangeListener(change -> {
                    if (change < 0 && prepared) pause();
                }, this.main).build();
    }

    boolean owns(View controls) { return root == controls; }

    boolean toggle(View controls) {
        if (!owns(controls)) return false;
        if (prepared) {
            if (player.isPlaying()) pause();
            else start();
        } else close();
        return true;
    }

    void preview(View controls, File file) {
        attach(controls);
        prepare(file, true);
    }

    void play(View controls, Call call) {
        attach(controls);
        clock.setText(R.string.chat_loading);
        download.fetch(context, main, call, file -> prepare(file, false), this::failed);
    }

    private void attach(View controls) {
        close();
        root = controls;
        wave = root.findViewById(R.id.voiceWave);
        clock = root.findViewById(R.id.voiceClock);
        if (clock == null) clock = root.findViewById(android.R.id.message);
    }

    private void prepare(File source, boolean preview) {
        try {
            MediaPlayer next = new MediaPlayer();
            player = next;
            next.setAudioAttributes(attributes);
            next.setDataSource(source.getAbsolutePath());
            next.setOnPreparedListener(ready -> {
                if (ready != player) return;
                prepared = true;
                wave.setMax(Math.max(1, ready.getDuration()));
                wave.setEnabled(true);
                wave.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                    @Override public void onStartTrackingTouch(SeekBar bar) {}
                    @Override public void onStopTrackingTouch(SeekBar bar) {}
                    @Override public void onProgressChanged(SeekBar bar, int position, boolean fromUser) {
                        if (fromUser && ready == player) {
                            ready.seekTo(position);
                            clock.setText(duration(position));
                        }
                    }
                });
                start();
            });
            next.setOnCompletionListener(done -> {
                if (player != done) return;
                pause();
                done.seekTo(0);
                wave.setProgress(0);
                clock.setText(duration(done.getDuration()));
            });
            next.setOnErrorListener((broken, code, extra) -> {
                if (broken == player) failed();
                return true;
            });
            next.prepareAsync();
            if (!preview) analysis = decoder.submit(() -> {
                try {
                    float[] levels = VoicePcm.decode(source.getAbsolutePath(), null);
                    main.post(() -> { if (player == next) wave.levels(levels, false); });
                } catch (Exception ignored) { /* Playback does not depend on waveform analysis. */ }
            });
        } catch (Exception error) {
            failed();
        }
    }

    private void start() {
        try {
            if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                failed();
                return;
            }
            player.start();
            showPlaying(true);
            main.removeCallbacks(update);
            update.run();
        } catch (IllegalStateException error) {
            failed();
        }
    }

    private void showPlaying(boolean playing) {
        ImageView control = root.findViewById(R.id.voicePlay);
        if (control != null) {
            control.setImageResource(playing ? R.drawable.voice_ic_pause : R.drawable.voice_ic_play);
            control.setContentDescription(context.getString(playing ? R.string.chat_voice_pause : R.string.chat_voice_play));
        } else {
            TextView button = root.findViewById(android.R.id.button3);
            button.setText(playing ? R.string.chat_voice_pause : R.string.media_play);
            button.setCompoundDrawablesWithIntrinsicBounds(0,
                    playing ? R.drawable.voice_ic_pause : R.drawable.voice_ic_listen, 0, 0);
            androidx.core.widget.TextViewCompat.setCompoundDrawableTintList(button, context.getColorStateList(R.color.luma_text));
        }
    }

    private final Runnable update = new Runnable() {
        @Override public void run() {
            if (!prepared) return;
            int position = player.getCurrentPosition();
            wave.setProgress(position);
            clock.setText(duration(position));
            if (player.isPlaying()) main.postDelayed(this, 100);
        }
    };

    private void pause() {
        main.removeCallbacks(update);
        if (prepared && player.isPlaying()) player.pause();
        showPlaying(false);
        audio.abandonAudioFocusRequest(focus);
    }

    static String duration(long ms) {
        long seconds = Math.max(0, ms / 1000);
        return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
    }

    private void failed() {
        close();
        Toast.makeText(context, R.string.media_unavailable, Toast.LENGTH_SHORT).show();
    }

    @Override public void close() {
        if (root == null) return;
        main.removeCallbacks(update);
        showPlaying(false);
        wave.setOnSeekBarChangeListener(null);
        wave.setEnabled(false);
        wave.setProgress(0);
        if (prepared) clock.setText(duration(wave.getMax()));
        else if (clock.getTag() instanceof CharSequence) clock.setText((CharSequence) clock.getTag());
        prepared = false;
        if (analysis != null) analysis.cancel(true);
        analysis = null;
        if (player != null) player.release();
        player = null;
        root = null;
        clock = null;
        wave = null;
        download.close();
        audio.abandonAudioFocusRequest(focus);
    }
}
