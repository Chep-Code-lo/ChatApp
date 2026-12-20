package com.example.chatapp.config;

import com.example.chatapp.common.security.CurrentUser;
import com.example.chatapp.common.security.SecurityErrorWriter;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import lombok.RequiredArgsConstructor;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

@Component
@Order(-90)
@RequiredArgsConstructor
public class RequestLimits extends OncePerRequestFilter {
    private static final int MAX_JSON = 1024 * 1024;
    private static final String TRANSLATIONS = "/api/v1/messages/{messageId}/translations";
    private static final PathPatternRequestMatcher TRANSLATION_REQUEST =
            PathPatternRequestMatcher.withDefaults().matcher(TRANSLATIONS);
    private static final PathPatternRequestMatcher DIRECT_CALL =
            PathPatternRequestMatcher.withDefaults().matcher("/api/v1/direct-chat/conversations/{id}/calls");
    private static final PathPatternRequestMatcher DIRECT_VOICE =
            PathPatternRequestMatcher.withDefaults().matcher("/api/v1/direct-chat/conversations/{id}/voice");
    private static final Map<String, Integer> LIMITS = Map.of(
            "/api/v1/files", 20, "/api/v1/calls", 10, TRANSLATIONS, 20, "ai", 60);
    private final SecurityErrorWriter errors;
    private record Bucket(long user, String path) {}
    private final Map<Bucket, ArrayDeque<Long>> history = new HashMap<>();

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        var auth = SecurityContextHolder.getContext().getAuthentication();
        if ("POST".equals(request.getMethod()) && auth != null && auth.getPrincipal() instanceof CurrentUser user) {
            String path = bucket(request);
            long wait = LIMITS.containsKey(path) ? acquire(user.userId(), path, System.nanoTime()) : 0;
            if (wait > 0) {
                response.setHeader("Retry-After", Long.toString(wait));
                errors.write(response, HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED", "Vui lòng thử lại sau.");
                return;
            }
        }
        String type = request.getContentType();
        if (type != null && type.toLowerCase(Locale.ROOT).split(";", 2)[0].strip().endsWith("json")) {
            long size = request.getContentLengthLong();
            byte[] chunked = size < 0 ? request.getInputStream().readNBytes(MAX_JSON + 1) : null;
            if (size > MAX_JSON || chunked != null && chunked.length > MAX_JSON) {
                errors.write(response, HttpStatus.CONTENT_TOO_LARGE, "VALIDATION_ERROR", "JSON vượt quá 1 MB.");
                return;
            }
            if (chunked != null) request = buffered(request, chunked);
        }
        chain.doFilter(request, response);
    }

    private static String bucket(HttpServletRequest request) {
        if (request.getRequestURI().contains("/ai/")) return "ai";
        if (TRANSLATION_REQUEST.matches(request)) return TRANSLATIONS;
        if (DIRECT_CALL.matches(request)) return "/api/v1/calls";
        if (DIRECT_VOICE.matches(request)) return "/api/v1/files";
        return request.getServletPath();
    }

    synchronized long acquire(long user, String path, long now) {
        var times = history.computeIfAbsent(new Bucket(user, path), k -> new ArrayDeque<>());
        while (!times.isEmpty() && now - times.getFirst() >= 60_000_000_000L) times.removeFirst();
        if (times.size() >= LIMITS.get(path)) return 60 - (now - times.getFirst()) / 1_000_000_000L;
        times.addLast(now);
        return 0;
    }

    @Scheduled(fixedDelay = 60000)
    synchronized void prune() {
        long now = System.nanoTime();
        history.values().removeIf(times -> now - times.getLast() >= 60_000_000_000L);
    }

    private static HttpServletRequest buffered(HttpServletRequest request, byte[] content) {
        return new HttpServletRequestWrapper(request) {
            private final ByteArrayInputStream bytes = new ByteArrayInputStream(content);
            @Override
            public ServletInputStream getInputStream() {
                return new ServletInputStream() {
                    public boolean isFinished() { return bytes.available() == 0; }
                    public boolean isReady() { return true; }
                    public void setReadListener(ReadListener listener) { throw new UnsupportedOperationException(); }
                    public int read() { return bytes.read(); }
                    public int read(byte[] b, int off, int len) { return bytes.read(b, off, len); }
                };
            }
        };
    }
}
