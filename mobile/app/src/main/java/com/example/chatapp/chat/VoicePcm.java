package com.example.chatapp.chat;

import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Decode the attachment, never the microphone. Feed mono 16-bit PCM to Android speech. */
final class VoicePcm {
    static final int RATE = 16000;
    private VoicePcm() {}

    static float[] decode(String path, OutputStream pcm) throws IOException {
        MediaExtractor source = new MediaExtractor();
        MediaCodec decoder = null;
        try {
            source.setDataSource(path);
            for (int i = 0; i < source.getTrackCount(); i++) {
                MediaFormat format = source.getTrackFormat(i);
                String mime = format.getString(MediaFormat.KEY_MIME);
                if (mime == null || !mime.startsWith("audio/")) continue;
                source.selectTrack(i);
                decoder = MediaCodec.createDecoderByType(mime);
                decoder.configure(format, null, null, 0);
                decoder.start();
                return read(source, decoder, pcm);
            }
            throw new IOException("No audio track");
        } finally {
            if (decoder != null) decoder.release();
            source.release();
        }
    }

    private static float[] read(MediaExtractor source, MediaCodec decoder, OutputStream pcm) throws IOException {
        MediaCodec.BufferInfo out = new MediaCodec.BufferInfo();
        boolean ended = false;
        int rate = 0, channels = 0, idle = 0;
        Samples samples = new Samples(pcm);
        while (!Thread.currentThread().isInterrupted()) {
            if (!ended) {
                int index = decoder.dequeueInputBuffer(10_000);
                if (index >= 0) {
                    int size = source.readSampleData(decoder.getInputBuffer(index), 0);
                    ended = size < 0;
                    decoder.queueInputBuffer(index, 0, Math.max(0, size), ended ? 0 : source.getSampleTime(),
                            ended ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                    if (!ended) source.advance();
                }
            }
            int output = decoder.dequeueOutputBuffer(out, 10_000);
            if (output == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                MediaFormat format = decoder.getOutputFormat();
                rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                if (rate < 8000 || rate > 192000 || channels < 1 || channels > 8
                        || format.getInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                        != AudioFormat.ENCODING_PCM_16BIT) throw new IOException("Unsupported PCM");
            } else if (output >= 0) {
                idle = 0;
                try {
                    if (out.size > 0) {
                        if (channels == 0) throw new IOException("Missing audio format");
                        ByteBuffer data = decoder.getOutputBuffer(output).order(ByteOrder.LITTLE_ENDIAN);
                        data.position(out.offset).limit(out.offset + out.size);
                        samples.write(data, rate, channels);
                    }
                } finally {
                    decoder.releaseOutputBuffer(output, false);
                }
                if ((out.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return samples.peaks();
            } else if (++idle > 400) throw new IOException("Audio decode timeout");
        }
        throw new IOException("Audio cancelled");
    }

    private static final class Samples {
        private final OutputStream output;
        private final int[] maxima = new int[(VoiceTransfer.MAX_DURATION_MS + 2000) / 20];
        private int emitted, phase, sum, count;
        Samples(OutputStream output) { this.output = output; }

        void write(ByteBuffer data, int rate, int channels) throws IOException {
            while (data.remaining() >= channels * 2) {
                int mono = 0;
                for (int c = 0; c < channels; c++) mono += data.getShort();
                sum += mono / channels;
                count++;
                phase += RATE;
                if (phase < rate) continue;
                int value = sum / count;
                sum = count = 0;
                while (phase >= rate) {
                    phase -= rate;
                    int bucket = emitted++ / (RATE / 50);
                    if (bucket >= maxima.length) throw new IOException("Voice too long");
                    maxima[bucket] = Math.max(maxima[bucket], Math.abs(value));
                    if (output != null) {
                        output.write(value & 255);
                        output.write((value >> 8) & 255);
                    }
                }
            }
        }

        float[] peaks() throws IOException {
            if (emitted == 0) throw new IOException("Empty voice");
            float[] levels = new float[(emitted - 1) / (RATE / 50) + 1];
            for (int i = 0; i < levels.length; i++) levels[i] = (float) Math.sqrt(maxima[i] / 32768f);
            return levels;
        }
    }
}
