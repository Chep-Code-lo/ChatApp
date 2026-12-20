package com.example.chatapp.chat;

import android.os.Handler;
import android.os.Looper;
import com.example.chatapp.R;
import java.io.InterruptedIOException;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import okhttp3.Call;
import org.json.JSONException;
import org.json.JSONObject;

/** One replaceable job per visible surface. Never occupy chat's ordered history/receipt queue. */
final class ChatAiRequests {
    private static final ThreadPoolExecutor WORK = new ThreadPoolExecutor(2, 3, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(8));
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private final ChatActivity host;
    private Job current;

    ChatAiRequests(ChatActivity host) { this.host = host; }

    void cancel() {
        if (current != null) {
            current.cancel();
            current = null;
        }
    }

    void send(String path, String method, Map<String, ?> params, BiConsumer<JSONObject, Exception> result) {
        cancel();
        ChatActivity.Session owner = host.session;
        current = new Job(owner, path, method, params, (value, error) -> {
            current = null;
            if (owner.isActive() && host.foreground && !host.isFinishing() && !host.isDestroyed()) {
                result.accept(value, error);
            }
        });
        try {
            WORK.execute(current);
        } catch (RejectedExecutionException busy) {
            current.deliver(null, busy);
        }
    }

    private static final class Job implements Runnable {
        final ChatActivity.Session owner;
        final String path, method;
        final Map<String, ?> params;
        volatile BiConsumer<JSONObject, Exception> callback;
        volatile Call call;

        Job(ChatActivity.Session owner, String path, String method, Map<String, ?> params,
                BiConsumer<JSONObject, Exception> callback) {
            this.owner = owner;
            this.path = path;
            this.method = method;
            this.params = params;
            this.callback = callback;
        }

        void cancel() {
            callback = null; // release the previous window even during a slow provider call
            WORK.remove(this);
            Call active = call;
            if (active != null) active.cancel();
        }

        @Override public void run() {
            if (callback == null || !owner.isActive()) return;
            try {
                JSONObject result = owner.data.assistant(path, method, params == null ? null : new JSONObject(params),
                        request -> {
                            call = request;
                            if (callback == null || !owner.isActive()) request.cancel();
                        });
                if (result == null) throw new JSONException("Missing response");
                MAIN.post(() -> deliver(result, null));
            } catch (Exception error) {
                MAIN.post(() -> deliver(null, error));
            }
        }

        void deliver(JSONObject result, Exception error) {
            BiConsumer<JSONObject, Exception> action = callback;
            callback = null;
            if (action != null) action.accept(result, error);
        }
    }

    static int message(Exception error) {
        switch (ChatActivity.apiErrorCode(error)) {
            case "AI_DISABLED":
            case "AI_NOT_CONFIGURED": return R.string.ai_unavailable;
            case "AI_CONSENT_REQUIRED": return R.string.ai_consent;
            case "AI_ACCESS_DENIED": return R.string.ai_denied;
            case "AI_SENSITIVE_CONTENT": return R.string.ai_sensitive;
            case "AI_REQUEST_CANCELLED": return R.string.ai_cancelled;
            case "AI_CONTEXT_EMPTY": return R.string.ai_empty;
            case "AI_BUDGET_EXCEEDED":
            case "AI_RATE_LIMITED": return R.string.ai_limit;
            case "AI_UNSUPPORTED_LANGUAGE": return R.string.ai_language_error;
            case "AI_SOURCE_CHANGED": return R.string.ai_changed;
            case "AI_PROVIDER_TIMEOUT": return R.string.ai_timeout;
            case "AI_PROVIDER_UNAVAILABLE": return R.string.ai_busy;
            case "AI_INVALID_RESPONSE": return R.string.ai_invalid;
            default:
                if (error instanceof InterruptedIOException) return R.string.ai_timeout;
                if (error instanceof JSONException) return R.string.ai_invalid;
                if (error instanceof RejectedExecutionException) return R.string.ai_busy;
                switch (ChatActivity.httpStatus(error)) {
                    case 400: return R.string.ai_input_error;
                    case 401: case 403: case 404: return R.string.ai_denied;
                    case 429: return R.string.ai_limit;
                    case 503: return R.string.ai_busy;
                    default: return R.string.ai_failed;
                }
        }
    }
}
