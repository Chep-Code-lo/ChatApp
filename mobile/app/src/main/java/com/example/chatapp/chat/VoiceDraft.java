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
        return SystemClock.elapsedRealtime() - start;
    }

    void finish() {
        MediaRecorder active = recorder;
        if (active == null) {
            return;
        }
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
