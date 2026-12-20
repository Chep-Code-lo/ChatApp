package com.example.chatapp.chat;

import android.content.Context;
import android.media.MediaRecorder;
import android.os.SystemClock;
import java.io.File;
import java.io.IOException;

final class VoiceDraft implements AutoCloseable {
    final VoiceSendState send = new VoiceSendState();
    private final int maxBytes;
    final File file;
    private MediaRecorder recorder;
    private long start;
    private long duration;
    private final float[] peaks = new float[VoiceTransfer.MAX_DURATION_MS / 60 + 2];
    private int samples;

    VoiceDraft(Context context, boolean sharedMedia) throws IOException {
        maxBytes = sharedMedia ? VoiceTransfer.MAX_BYTES : VoiceTransfer.DIRECT_MAX_BYTES;
        file = File.createTempFile("direct-voice-", ".m4a", context.getCacheDir());
        try {
            recorder = new MediaRecorder(context);
            recorder.setAudioSource(MediaRecorder.AudioSource.MIC);
            recorder.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4);
            recorder.setAudioEncoder(MediaRecorder.AudioEncoder.AAC);
            recorder.setAudioEncodingBitRate(64_000);
            recorder.setAudioSamplingRate(44_100);
            recorder.setMaxDuration(VoiceTransfer.MAX_DURATION_MS);
            recorder.setMaxFileSize(maxBytes);
            recorder.setOutputFile(file.getAbsolutePath());
            recorder.prepare();
            recorder.start();
            start = SystemClock.elapsedRealtime();
        } catch (IOException | RuntimeException failure) {
            close();
            throw failure;
        }
    }

    boolean recording() {
        return recorder != null;
    }

    long elapsed() {
        return recording() ? SystemClock.elapsedRealtime() - start : duration;
    }

    float[] waveform() {
        if (recorder != null && samples < peaks.length) {
            try {
                float amplitude = (float) Math.sqrt(recorder.getMaxAmplitude() / 32768f);
                peaks[samples++] = amplitude;
            } catch (IllegalStateException ignored) {
                // A system recorder limit may have stopped the microphone.
            }
        }
        return java.util.Arrays.copyOfRange(peaks, recording() ? Math.max(0, samples - 54) : 0, samples);
    }

    void finish() {
        MediaRecorder active = recorder;
        if (active == null) {
            return;
        }
        duration = elapsed();
        recorder = null;
        try {
            active.stop();
        } finally {
            active.release();
        }
        if (file.length() == 0 || file.length() > maxBytes) {
            throw new IllegalStateException("Invalid voice recording size");
        }
    }

    @Override
    public void close() {
        MediaRecorder active = recorder;
        recorder = null;
        try {
            if (active != null) {
                active.release();
            }
        } finally {
            file.delete();
        }
    }
}
