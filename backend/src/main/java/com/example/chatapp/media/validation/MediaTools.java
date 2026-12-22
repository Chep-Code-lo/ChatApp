package com.example.chatapp.media.validation;

import com.example.chatapp.common.exception.ApiException;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.FutureTask;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class MediaTools {
    private final Semaphore slots;
    private final String probe;
    private final String ffmpeg;

    public MediaTools(@Value("${app.media.processes:2}") int processes,
                      @Value("${app.media.ffprobe:ffprobe}") String probe,
                      @Value("${app.media.ffmpeg:ffmpeg}") String ffmpeg) {
        slots = new Semaphore(Math.clamp(processes, 1, 8), true);
        this.probe = probe;
        this.ffmpeg = ffmpeg;
    }

    public byte[] inspect(Path file, String format) {
        return run(probe, file, format, List.of("-show_entries",
                "stream=codec_type,codec_name,width,height,duration,sample_rate:format=duration",
                "-of", "json"), 6);
    }

    public void thumbnail(Path file, String format, Path destination) {
        run(ffmpeg, file, format, List.of("-map", "0:v:0", "-an", "-frames:v", "1",
                "-vf", "scale=w='min(320,iw)':h='min(320,ih)':force_original_aspect_ratio=decrease",
                "-threads", "1", "-f", "image2", "-c:v", "mjpeg", "-update", "1", "-y",
                destination.toString()), 12);
    }

    private byte[] run(String executable, Path file, String format, List<String> options, int timeout) {
        var command = new ArrayList<>(List.of(executable, "-v", "error", "-protocol_whitelist", "file",
                "-max_alloc", "67108864", "-probesize", "4194304", "-analyzeduration", "3000000",
                "-threads", "1", "-f", format, "-i", file.toString()));
        command.addAll(options);
        boolean acquired = false;
        Process child = null;
        try {
            acquired = slots.tryAcquire(1, TimeUnit.SECONDS);
            if (!acquired) throw unavailable();
            child = new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            child.getOutputStream().close();
            var input = child.getInputStream();
            var output = new FutureTask<>(() -> {
                try (input) {
                    return input.readNBytes(65537);
                }
            });
            Thread.startVirtualThread(output);
            if (!child.waitFor(timeout, TimeUnit.SECONDS) || child.exitValue() != 0) {
                throw MediaInspector.unsupported();
            }
            byte[] result = output.get(1, TimeUnit.SECONDS);
            if (result.length > 65536) throw MediaInspector.unsupported();
            return result;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw unavailable();
        } catch (IOException | java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            throw unavailable();
        } finally {
            if (child != null && child.isAlive()) child.destroyForcibly();
            if (child != null && child.isAlive()) child.onExit().thenRun(slots::release);
            else if (acquired) slots.release();
        }
    }

    private static ApiException unavailable() {
        return new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "SERVICE_UNAVAILABLE",
                "Bộ xử lý media tạm thời không khả dụng.");
    }
}
