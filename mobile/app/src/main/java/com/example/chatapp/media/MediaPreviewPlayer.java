package com.example.chatapp.media;

import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateUtils;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.MediaController;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.VideoView;
import com.example.chatapp.R;
import com.google.android.material.button.MaterialButton;
import java.io.File;
import java.io.IOException;

/** One preview per instance, owned by the dialog. The downloader owns the cache file. */
final class MediaPreviewPlayer implements AutoCloseable {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager audio;
    private final VideoView video;
    private final Button play;
    private final SeekBar seek;
    private final TextView time;
    private final Runnable onError;
    private AudioFocusRequest focus;
    private AudioAttributes attributes;
    private MediaPlayer voice;
    private MediaController controller;
    private boolean ready, closed, dragging;

    MediaPreviewPlayer(View root, Runnable onError) {
        this.onError = onError;
        audio = root.getContext().getSystemService(AudioManager.class);
        video = root.findViewById(R.id.mediaPreviewVideo);
        play = root.findViewById(R.id.mediaPreviewPlayButton);
        seek = root.findViewById(R.id.mediaPreviewSeek);
        time = root.findViewById(R.id.mediaPreviewHint);
    }

    void prepare(File file, boolean isVideo) {
        if (closed || voice != null || controller != null) return;
        attributes = new AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(isVideo ? AudioAttributes.CONTENT_TYPE_MOVIE : AudioAttributes.CONTENT_TYPE_SPEECH)
                .build();
        video.setVisibility(isVideo ? View.VISIBLE : View.GONE);
        play.setVisibility(isVideo ? View.GONE : View.VISIBLE);
        seek.setVisibility(isVideo ? View.GONE : View.VISIBLE);
        try {
            if (isVideo) prepareVideo(file);
            else prepareVoice(file);
        } catch (IOException | RuntimeException failure) {
            fail();
        }
    }

    private void prepareVoice(File file) throws IOException {
        time.setText(R.string.media_preview_loading);
        play.setEnabled(false);
        seek.setEnabled(false);
        setPlaying(false);
        voice = new MediaPlayer();
        voice.setAudioAttributes(attributes);
        voice.setDataSource(file.getAbsolutePath());
        voice.setOnPreparedListener(player -> {
            if (closed || player != voice) return;
            ready = true;
            int duration = player.getDuration();
            play.setEnabled(true);
            seek.setEnabled(duration > 0);
            seek.setMax(Math.max(0, duration));
            showPosition(0);
        });
        voice.setOnCompletionListener(player -> {
            if (closed || player != voice) return;
            main.removeCallbacks(tick);
            abandonFocus();
            setPlaying(false);
            showPosition(seek.getMax());
        });
        voice.setOnErrorListener((player, code, extra) -> {
            if (player == voice) fail();
            return true;
        });
        play.setOnClickListener(view -> {
            if (!ready) return;
            if (voice.isPlaying()) pause();
            else start();
        });
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) { dragging = true; }
            @Override public void onProgressChanged(SeekBar bar, int position, boolean fromUser) {
                if (!fromUser || !ready) return;
                showPosition(position);
                if (!dragging) voice.seekTo(position);
            }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                if (ready) voice.seekTo(bar.getProgress());
            }
        });
        voice.prepareAsync();
    }

    private void prepareVideo(File file) {
        // VideoView otherwise takes focus while merely opening a file, before the user presses play.
        video.setAudioFocusRequest(AudioManager.AUDIOFOCUS_NONE);
        video.setAudioAttributes(attributes);
        controller = new MediaController(video.getContext());
        video.setMediaController(controller);
        video.setOnPreparedListener(player -> {
            if (closed) return;
            ready = true;
            controller.setMediaPlayer(new VideoControls());
            video.seekTo(1);
            main.post(this::showControls);
        });
        video.setOnCompletionListener(player -> {
            abandonFocus();
            showControls();
        });
        video.setOnErrorListener((player, code, extra) -> {
            fail();
            return true;
        });
        video.setOnKeyListener((view, key, event) -> {
            if (!ready || event.getAction() != KeyEvent.ACTION_DOWN) return false;
            switch (key) {
                case KeyEvent.KEYCODE_MEDIA_PLAY: start(); return true;
                case KeyEvent.KEYCODE_MEDIA_STOP:
                case KeyEvent.KEYCODE_MEDIA_PAUSE: pause(); return true;
                case KeyEvent.KEYCODE_HEADSETHOOK:
                case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                    if (video.isPlaying()) pause(); else start();
                    return true;
                default: return false;
            }
        });
        video.setVideoPath(file.getAbsolutePath());
    }

    private void showControls() {
        if (ready && controller != null && video.isAttachedToWindow()) controller.show(0);
    }

    private final class VideoControls implements MediaController.MediaPlayerControl {
        @Override public void start() { MediaPreviewPlayer.this.start(); }
        @Override public void pause() { MediaPreviewPlayer.this.pause(); }
        @Override public int getDuration() { return video.getDuration(); }
        @Override public int getCurrentPosition() { return video.getCurrentPosition(); }
        @Override public void seekTo(int position) { if (ready) video.seekTo(position); }
        @Override public boolean isPlaying() { return video.isPlaying(); }
        @Override public int getBufferPercentage() { return video.getBufferPercentage(); }
        @Override public boolean canPause() { return video.canPause(); }
        @Override public boolean canSeekBackward() { return video.canSeekBackward(); }
        @Override public boolean canSeekForward() { return video.canSeekForward(); }
        @Override public int getAudioSessionId() { return video.getAudioSessionId(); }
    }

    private void start() {
        if (!ready || focus != null) return;
        try {
            AudioFocusRequest request = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(attributes).setWillPauseWhenDucked(true)
                    .setOnAudioFocusChangeListener(change -> { if (change < 0) pause(); }, main).build();
            if (audio == null || audio.requestAudioFocus(request) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                fail();
                return;
            }
            focus = request;
            if (voice != null) {
                voice.start();
                setPlaying(true);
                tick.run();
            } else {
                video.start();
            }
        } catch (IllegalStateException failure) {
            fail();
        }
    }

    private void pause() {
        if (!ready) return;
        main.removeCallbacks(tick);
        try {
            if (voice != null) {
                if (voice.isPlaying()) voice.pause();
                setPlaying(false);
            } else {
                video.pause();
                showControls();
            }
        } catch (IllegalStateException failure) {
            fail();
        } finally {
            abandonFocus();
        }
    }

    private void abandonFocus() {
        if (focus == null) return;
        audio.abandonAudioFocusRequest(focus);
        focus = null;
    }

    private void setPlaying(boolean playing) {
        play.setText(playing ? R.string.media_preview_pause : R.string.media_play);
        if (play instanceof MaterialButton) {
            ((MaterialButton) play).setIconResource(playing ? 0 : R.drawable.lucide_play);
        }
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!ready || voice == null || focus == null) return;
            if (!dragging) showPosition(voice.getCurrentPosition());
            main.postDelayed(this, 250);
        }
    };

    private void showPosition(int position) {
        seek.setProgress(position);
        String elapsed = DateUtils.formatElapsedTime(position / 1000);
        time.setText(seek.getMax() > 0 ? elapsed + " / " + DateUtils.formatElapsedTime(seek.getMax() / 1000) : elapsed);
    }

    private void fail() {
        if (closed) return;
        close();
        onError.run();
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        ready = false;
        main.removeCallbacksAndMessages(null);
        abandonFocus();
        play.setOnClickListener(null);
        seek.setOnSeekBarChangeListener(null);
        play.setVisibility(View.GONE);
        seek.setVisibility(View.GONE);
        if (voice != null) {
            voice.release();
            voice = null;
        }
        if (controller != null) {
            video.setOnPreparedListener(null);
            video.setOnCompletionListener(null);
            video.setOnErrorListener((player, code, extra) -> true);
            video.setOnKeyListener(null);
            video.setMediaController(null);
            video.suspend();
            video.setVideoURI(null);
            video.setVisibility(View.GONE);
            controller = null;
        }
    }
}
