package com.example.chatapp.chat;

import android.content.Intent;
import android.media.AudioFormat;
import android.os.Bundle;
import android.os.Handler;
import android.os.ParcelFileDescriptor;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.view.View;
import android.widget.TextView;
import com.example.chatapp.R;
import java.io.BufferedOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.Closeable;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import okhttp3.Call;

/** Transcripts live only in the current conversation. There is no network recognizer fallback. */
final class VoiceTranscript implements AutoCloseable {
    interface AudioSource { Call open() throws IOException; }

    interface Engine {
        boolean available();
        void start(Intent intent, RecognitionListener listener);
        void release();
    }

    private final Engine engine;
    private final ChatConversationActivity host;
    private final ExecutorService worker;
    private final Handler main;
    private final LinkedHashMap<Long, String> results = new LinkedHashMap<>(16, .75f, true);
    private Task current;

    VoiceTranscript(ChatConversationActivity host, ExecutorService worker) {
        this(host, worker, new Engine() {
            private SpeechRecognizer recognizer;

            @Override public boolean available() {
                return SpeechRecognizer.isOnDeviceRecognitionAvailable(host);
            }

            @Override public void start(Intent intent, RecognitionListener listener) {
                recognizer = SpeechRecognizer.createOnDeviceSpeechRecognizer(host);
                recognizer.setRecognitionListener(listener);
                recognizer.startListening(intent);
            }

            @Override public void release() {
                if (recognizer != null) recognizer.destroy();
                recognizer = null;
            }
        });
    }

    VoiceTranscript(ChatConversationActivity host, ExecutorService worker, Engine engine) {
        this.engine = engine;
        this.host = host;
        this.worker = worker;
        main = new Handler(host.main.getLooper());
    }

    void unbind(View view) {
        if (current != null && current.view == view) close();
    }

    void bind(View view, long id) {
        if (current != null && current.view == view && current.id == id) return;
        unbind(view);
        String text = results.get(id);
        display(view, text);
    }

    void toggle(View view, long id, AudioSource audio) {
        TextView panel = view.findViewById(R.id.voiceTranscript);
        if (current != null && current.view == view) {
            close();
            return;
        }
        String saved = results.get(id);
        if (saved != null) {
            display(view, panel.isShown() ? null : saved);
            return;
        }
        close();
        if (!engine.available()) {
            display(view, panel.isShown() ? null : host.getString(R.string.voice_offline_unavailable));
            return;
        }
        current = new Task(view, id);
        try {
            current.begin(audio.open());
        } catch (IOException | RuntimeException failure) {
            current.fail(R.string.voice_transcribe_failed);
        }
    }

    private void display(View view, String text) {
        TextView panel = view.findViewById(R.id.voiceTranscript);
        panel.setText(text);
        panel.setVisibility(text == null ? View.GONE : View.VISIBLE);
        view.findViewById(R.id.voiceTranscribe).setSelected(text != null);
    }

    @Override public void close() {
        if (current != null) {
            display(current.view, null);
            current.release();
        }
    }

    private final class Task implements RecognitionListener {
        final View view;
        final long id;
        final VoiceDownload download = new VoiceDownload();
        final StringBuilder segments = new StringBuilder();
        final Runnable timeout = () -> fail(R.string.voice_transcribe_failed);
        ParcelFileDescriptor input;
        Future<?> decoding;

        Task(View view, long id) {
            this.view = view;
            this.id = id;
        }

        void begin(Call audio) {
            display(view, host.getString(R.string.voice_transcribing));
            main.postDelayed(timeout, 60000L);
            download.fetch(host, main, audio, file -> decoding = worker.submit(() -> decode(file)),
                    () -> fail(R.string.voice_transcribe_failed));
        }

        private void decode(File file) {
            File pcm = null;
            try {
                pcm = File.createTempFile("voice-pcm-", ".raw", host.getCacheDir());
                float[] levels;
                try (var sink = new BufferedOutputStream(Files.newOutputStream(pcm.toPath()))) {
                    levels = VoicePcm.decode(file.getAbsolutePath(), sink);
                }
                ParcelFileDescriptor fd = ParcelFileDescriptor.open(pcm, ParcelFileDescriptor.MODE_READ_ONLY);
                if (!main.post(() -> recognize(fd, levels))) closeDescriptor(fd);
            } catch (Exception failure) {
                main.post(() -> fail(R.string.voice_transcribe_failed));
            } finally {
                if (pcm != null) pcm.delete();
            }
        }

        private void recognize(ParcelFileDescriptor fd, float[] levels) {
            if (current != this || host.sessionIdentity() == null || !host.foreground) {
                closeDescriptor(fd);
                if (current == this) close();
                return;
            }
            download.close();
            input = fd;
            main.removeCallbacks(timeout);
            main.postDelayed(timeout, 20000L + levels.length * 20L);
            view.<VoiceWaveform>findViewById(R.id.voiceWave).levels(levels, false);
            Locale locale = host.getResources().getConfiguration().getLocales().get(0);
            Intent intent = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                    .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi".equals(locale.getLanguage()) ? "vi-VN" : locale.toLanguageTag())
                    .putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, input)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, VoicePcm.RATE)
                    .putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                    .putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_AUDIO_SOURCE);
            try {
                engine.start(intent, this);
            } catch (RuntimeException unavailable) {
                fail(R.string.voice_offline_unavailable);
            }
        }

        private String best(Bundle result) {
            List<String> matches = result == null ? null : result.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
            return matches == null || matches.isEmpty() || matches.get(0) == null ? "" : matches.get(0).strip();
        }

        @Override public void onSegmentResults(Bundle result) {
            if (current != this || host.sessionIdentity() == null) return;
            String text = best(result);
            if (text.isEmpty()) return;
            if (segments.length() > 0) segments.append(' ');
            segments.append(text);
            display(view, segments.toString());
        }

        @Override public void onEndOfSegmentedSession() { finish(segments.toString()); }

        @Override public void onResults(Bundle result) {
            String text = best(result);
            finish(text.isEmpty() ? segments.toString() : text);
        }

        private void finish(String text) {
            if (current != this) return;
            if (host.sessionIdentity() == null) { close(); return; }
            if (text.isBlank()) { fail(R.string.voice_transcribe_failed); return; }
            results.put(id, text);
            if (results.size() > 32) results.remove(results.keySet().iterator().next());
            display(view, text);
            release();
        }

        @Override public void onError(int code) {
            if (code == SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED || code == SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE
                    || code == SpeechRecognizer.ERROR_CLIENT || code == SpeechRecognizer.ERROR_SERVER_DISCONNECTED) {
                fail(R.string.voice_offline_unavailable);
            } else if (code == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                fail(R.string.chat_voice_permission);
            } else fail(R.string.voice_transcribe_failed);
        }

        void fail(int label) {
            if (current != this) return;
            display(view, host.getString(label));
            release();
        }

        void release() {
            current = null;
            main.removeCallbacks(timeout);
            download.close();
            if (decoding != null) decoding.cancel(true);
            engine.release();
            closeDescriptor(input);
        }

        @Override public void onReadyForSpeech(Bundle data) {}
        @Override public void onBeginningOfSpeech() {}
        @Override public void onRmsChanged(float rms) {}
        @Override public void onBufferReceived(byte[] buffer) {}
        @Override public void onEndOfSpeech() {}
        @Override public void onPartialResults(Bundle data) {}
        @Override public void onEvent(int type, Bundle data) {}
    }

    private static void closeDescriptor(Closeable fd) {
        if (fd != null) try { fd.close(); } catch (IOException ignored) {}
    }
}
