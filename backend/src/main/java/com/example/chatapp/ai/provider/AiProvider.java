package com.example.chatapp.ai.provider;

import com.example.chatapp.common.exception.ApiException;
import java.util.function.Consumer;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;

/**
 * Call only after permission/consent checks. Scope must carry their revisions.
 * Callers recheck permissions before returning any result, including cache hits.
 */
public interface AiProvider {
    record Result(JsonNode body, boolean cached) {
        @Override public String toString() { return "Result[cached=" + cached + "]"; }
    }

    boolean configured();

    boolean enabled(String feature);

    Result call(long userId, String feature, String scope, String instructions, Object data,
                boolean refresh, Consumer<JsonNode> validate);

    /** Recheck mutable permissions immediately before disclosing data, including after queueing. */
    default Result call(long userId, String feature, String scope, String instructions, Object data,
                        boolean refresh, Runnable beforeSend, Consumer<JsonNode> validate) {
        beforeSend.run();
        return call(userId, feature, scope, instructions, data, refresh, validate);
    }

    final class RateLimited extends ApiException {
        private final long retryAfter;

        RateLimited(long retryAfter) {
            super(HttpStatus.TOO_MANY_REQUESTS, "AI_RATE_LIMITED", "Đã đạt giới hạn sử dụng AI. Thử lại sau.");
            this.retryAfter = Math.max(1, retryAfter);
        }

        public long retryAfter() { return retryAfter; }
    }
}
