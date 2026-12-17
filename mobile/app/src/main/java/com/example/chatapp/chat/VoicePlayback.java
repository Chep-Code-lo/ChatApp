package com.example.chatapp.chat;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Handler;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import com.example.chatapp.R;
import java.util.Locale;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Response;

final class VoicePlayback implements AutoCloseable {
    private final Context context;
    private final Handler main;
    private final AudioManager audio;
    private final AudioAttributes attributes = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build();
    private MediaPlayer player;
    private AlertDialog dialog;
    private SeekBar seek;
    private TextView time;
    private Button toggle;
    private Call download;
    private File cache;
    private final AudioFocusRequest focus;

    VoicePlayback(Context context, Handler main) {
        this.context = context;
        // Delivery of a downloaded file must still run after Activity callbacks are cleared.
        this.main = new Handler(main.getLooper());
        audio = context.getSystemService(AudioManager.class);
        focus = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes).setOnAudioFocusChangeListener(change -> {
                    if (change < 0) {
                        pause();
                    }
                }, main).build();
    }

    private void showPlayer(boolean preview) {
        close();
        var layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        time = new TextView(context);
        time.setText(preview ? R.string.media_preview_loading : R.string.chat_loading);
        seek = new SeekBar(context);
        seek.setEnabled(false);
        toggle = new Button(context);
        toggle.setText(R.string.chat_voice_play);
        toggle.setEnabled(false);
        layout.addView(time);
        layout.addView(seek);
        layout.addView(toggle);
        dialog = new AlertDialog.Builder(context).setTitle(R.string.chat_voice_message).setView(layout)
                .setNegativeButton(preview ? R.string.chat_back : android.R.string.cancel, null).create();
        dialog.setOnDismissListener(dismissed -> {
            if (dialog == dismissed) {
                dialog = null;
                release();
            }
        });
        dialog.show();
    }

    void openDraft(File source) {
        showPlayer(true);
        // VoiceDraft owns the recording. Only downloaded files belong in cache.
        prepare(source, true);
    }

    void open(Call request) {
        showPlayer(false);
        download = request;
        request.enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException error) {
                main.post(() -> {
                    if (download == call) {
                        time.setText(R.string.chat_load_failed);
                    }
                });
            }

            @Override public void onResponse(Call call, Response response) {
                File temporary = null;
                try (response) {
                    if (!response.isSuccessful() || response.body() == null) {
                        throw new IOException("Voice download failed");
                    }
                    var body = response.body();
                    VoiceTransfer.validateResponse(response.code(), body.contentLength(), response.header("Content-Range"));
                    if (body.contentType() == null || !"audio".equals(body.contentType().type())) {
                        throw new IOException("Invalid voice content type");
                    }
                    temporary = File.createTempFile("direct-play-", ".m4a", context.getCacheDir());
                    try (var output = Files.newOutputStream(temporary.toPath())) {
                        VoiceTransfer.copy(body.byteStream(), output, body.contentLength());
                    }
                    File loaded = temporary;
                    if (!main.post(() -> {
                        if (download == call) {
                            download = null;
                            cache = loaded;
                            prepare(loaded, false);
                        } else {
                            loaded.delete();
                        }
                    })) {
                        loaded.delete();
                    }
                } catch (IOException failure) {
                    if (temporary != null) {
                        temporary.delete();
                    }
                    onFailure(call, failure);
                }
            }
        });
    }

    private void prepare(File source, boolean preview) {
        int errorMessage = preview ? R.string.media_unavailable : R.string.chat_load_failed;
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(attributes);
            player.setDataSource(source.getAbsolutePath());
            player.setOnPreparedListener(prepared -> {
                if (prepared != player || dialog == null || !dialog.isShowing()) {
                    return;
                }
                seek.setMax(prepared.getDuration());
                seek.setEnabled(true);
                toggle.setEnabled(true);
                update.run();
                if (preview) {
                    startPlayback();
                }
            });
            player.setOnCompletionListener(completed -> {
                if (completed == player) {
                    pause();
                }
            });
            player.setOnErrorListener((failed, code, extra) -> {
                if (failed == player) {
                    time.setText(errorMessage);
                    release();
                }
                return true;
            });
            player.prepareAsync();
        } catch (Exception failure) {
            time.setText(errorMessage);
            release();
            return;
        }
        toggle.setOnClickListener(view -> {
            if (player == null) {
                return;
            }
            if (player.isPlaying()) {
                pause();
            } else {
                startPlayback();
            }
        });
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onStartTrackingTouch(SeekBar bar) {}
            @Override public void onStopTrackingTouch(SeekBar bar) {}
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser && player != null) {
                    player.seekTo(progress);
                    time.setText(duration(progress) + " / " + duration(player.getDuration()));
                }
            }
        });
    }

    private void startPlayback() {
        if (player == null || dialog == null || !dialog.isShowing()) {
            return;
        }
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            return;
        }
        try {
            player.start();
            toggle.setText(R.string.chat_voice_pause);
            main.removeCallbacks(update);
            update.run();
        } catch (IllegalStateException failure) {
            time.setText(R.string.media_unavailable);
            release();
        }
    }

    private final Runnable update = new Runnable() {
        @Override public void run() {
            if (player == null) {
                return;
            }
            int position = player.getCurrentPosition();
            seek.setProgress(position);
            time.setText(duration(position) + " / " + duration(player.getDuration()));
            if (player.isPlaying()) {
                main.postDelayed(this, 250);
            }
        }
    };

    private void pause() {
        main.removeCallbacks(update);
        if (player != null && toggle.isEnabled() && player.isPlaying()) {
            player.pause();
        }
        if (toggle != null) {
            toggle.setText(R.string.chat_voice_play);
        }
        audio.abandonAudioFocusRequest(focus);
    }

    static String duration(long milliseconds) {
        long seconds = Math.max(0, milliseconds / 1_000);
        return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
    }

    private void release() {
        main.removeCallbacks(update);
        if (toggle != null) {
            toggle.setEnabled(false);
            toggle.setOnClickListener(null);
            seek.setEnabled(false);
            seek.setOnSeekBarChangeListener(null);
        }
        if (download != null) {
            download.cancel();
            download = null;
        }
        if (player != null) {
            player.release();
            player = null;
        }
        if (cache != null) {
            cache.delete();
            cache = null;
        }
        audio.abandonAudioFocusRequest(focus);
    }

    @Override public void close() {
        if (dialog != null) {
            dialog.dismiss();
            dialog = null;
        }
        release();
    }
}
