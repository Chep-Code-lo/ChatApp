package com.example.chatapp.chat;

import android.content.Context;
import android.os.Handler;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.function.Consumer;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.Response;

/** A single cancellable download, owned until the player or recognizer closes. */
final class VoiceDownload implements AutoCloseable {
    private Call current;
    private File file;

    void fetch(Context context, Handler main, Call request, Consumer<File> ready, Runnable failed) {
        close();
        current = request;
        request.enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException error) {
                main.post(() -> {
                    if (current == call) failed.run();
                });
            }

            @Override public void onResponse(Call call, Response response) {
                File temporary = null;
                try (response) {
                    var body = response.body();
                    if (!response.isSuccessful() || body == null || body.contentType() == null
                            || !"audio".equals(body.contentType().type())) throw new IOException("Invalid audio");
                    VoiceTransfer.validateResponse(response.code(), body.contentLength(), response.header("Content-Range"));
                    temporary = File.createTempFile("direct-play-", ".m4a", context.getCacheDir());
                    try (var output = Files.newOutputStream(temporary.toPath())) {
                        VoiceTransfer.copy(body.byteStream(), output, body.contentLength());
                    }
                    File loaded = temporary;
                    if (!main.post(() -> {
                        if (current == call) {
                            file = loaded;
                            current = null;
                            ready.accept(loaded);
                        } else loaded.delete();
                    })) loaded.delete();
                } catch (IOException | RuntimeException error) {
                    if (temporary != null) temporary.delete();
                    onFailure(call, new IOException(error));
                }
            }
        });
    }

    @Override public void close() {
        if (current != null) current.cancel();
        current = null;
        if (file != null) file.delete();
        file = null;
    }
}
