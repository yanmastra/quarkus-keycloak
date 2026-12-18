package io.yanmastra.quarkus.mcpoauth.oauth;

import io.yanmastra.quarkus.mcpoauth.McpOAuthConfig;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Counts requests per key in fixed windows, in memory. Each server counts for itself, which is enough while an
 * application runs as one instance.
 */
@ApplicationScoped
public class McpRateLimiter {

    public enum Limit {
        /** App registrations per client address. */
        REGISTER(Duration.ofHours(1)),
        /** Token requests per client address. */
        TOKEN(Duration.ofMinutes(1)),
        /** MCP requests per connection. */
        MCP(Duration.ofMinutes(1));

        final long windowMillis;

        Limit(Duration window) {
            this.windowMillis = window.toMillis();
        }
    }

    private static final int MAX_KEYS = 100_000;

    private record Window(long start, int count) {
    }

    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    @Inject
    McpOAuthConfig config;

    /** False when the key has used up its requests for now. */
    public boolean allow(Limit limit, String key) {
        long now = System.currentTimeMillis();
        if (windows.size() > MAX_KEYS) forgetOld(now);
        Window window = windows.compute(limit.name() + ":" + key, (k, old) ->
                old == null || now - old.start >= limit.windowMillis ? new Window(now, 1) : new Window(old.start, old.count + 1));
        return window.count <= max(limit);
    }

    private int max(Limit limit) {
        return switch (limit) {
            case REGISTER -> config.rateLimits().registerPerHour();
            case TOKEN -> config.rateLimits().tokenPerMinute();
            case MCP -> config.rateLimits().mcpPerMinute();
        };
    }

    void forgetOld(long now) {
        windows.entrySet().removeIf(e -> now - e.getValue().start >= Limit.valueOf(e.getKey().substring(0, e.getKey().indexOf(':'))).windowMillis);
    }
}
