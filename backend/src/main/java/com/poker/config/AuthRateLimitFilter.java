package com.poker.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Bounded-memory per-IP rate limiter for public authentication endpoints
 * (/api/auth/login, /api/auth/register, /api/auth/guest, /api/auth/launch).
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class AuthRateLimitFilter extends OncePerRequestFilter {

    private static final long WINDOW_MS = 60_000L;
    private static final int AUTH_LIMIT_PER_MIN = 30;
    private static final int LAUNCH_LIMIT_PER_MIN = 60;
    private static final int MAX_TRACKED_KEYS = 20_000;

    private final int authLimitPerMin;
    private final int launchLimitPerMin;

    public AuthRateLimitFilter() {
        this(AUTH_LIMIT_PER_MIN, LAUNCH_LIMIT_PER_MIN);
    }

    @Autowired
    public AuthRateLimitFilter(
            @Value("${app.auth.rate-limit-per-minute:" + AUTH_LIMIT_PER_MIN + "}") int authLimitPerMin,
            @Value("${app.auth.launch-rate-limit-per-minute:" + LAUNCH_LIMIT_PER_MIN + "}") int launchLimitPerMin) {
        this.authLimitPerMin = authLimitPerMin;
        this.launchLimitPerMin = launchLimitPerMin;
    }

    private record Window(long windowStartMs, AtomicInteger count) {
    }

    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        if (!"POST".equalsIgnoreCase(request.getMethod())) {
            return true;
        }
        String path = request.getRequestURI();
        return !("/api/auth/login".equals(path)
                || "/api/auth/register".equals(path)
                || "/api/auth/guest".equals(path)
                || "/api/auth/launch".equals(path));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String path = request.getRequestURI();
        int limit = "/api/auth/launch".equals(path) ? launchLimitPerMin : authLimitPerMin;
        String key = clientIp(request) + "|" + path;
        long now = System.currentTimeMillis();

        if (windows.size() > 5_000) {
            evictExpired(now);
        }

        if (windows.size() >= MAX_TRACKED_KEYS && !windows.containsKey(key)) {
            chain.doFilter(request, response);
            return;
        }

        Window window = windows.compute(key, (k, existing) -> {
            if (existing == null || now - existing.windowStartMs() >= WINDOW_MS) {
                return new Window(now, new AtomicInteger(1));
            }
            existing.count().incrementAndGet();
            return existing;
        });

        if (window.count().get() > limit) {
            long retryAfterSec = Math.max(1L, (WINDOW_MS - (now - window.windowStartMs()) + 999L) / 1000L);
            response.setStatus(429);
            response.setHeader("Retry-After", String.valueOf(retryAfterSec));
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.getWriter().write("{\"code\":\"RATE_LIMITED\",\"message\":\"Too many authentication attempts. Please wait a moment.\"}");
            return;
        }

        chain.doFilter(request, response);
    }

    private void evictExpired(long now) {
        windows.entrySet().removeIf(entry -> now - entry.getValue().windowStartMs() >= WINDOW_MS);
    }

    private static String clientIp(HttpServletRequest request) {
        String remote = request.getRemoteAddr();
        if (isTrustedProxy(remote)) {
            String forwarded = request.getHeader("X-Forwarded-For");
            if (forwarded != null && !forwarded.isBlank()) {
                int comma = forwarded.indexOf(',');
                String first = (comma >= 0 ? forwarded.substring(0, comma) : forwarded).trim();
                if (!first.isEmpty()) {
                    return first;
                }
            }
        }
        return remote == null ? "unknown" : remote;
    }

    private static boolean isTrustedProxy(String remote) {
        if (remote == null || remote.isBlank()) {
            return false;
        }
        if ("127.0.0.1".equals(remote) || "::1".equals(remote) || "0:0:0:0:0:0:0:1".equals(remote)) {
            return true;
        }
        return remote.startsWith("10.") || remote.startsWith("192.168.") || remote.startsWith("172.");
    }
}
