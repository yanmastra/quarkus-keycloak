package io.yanmastra.quarkus.mcpoauth.oauth;

import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import io.vertx.core.Vertx;
import io.yanmastra.quarkus.mcpoauth.McpOAuthConfig;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Duration;

/** Deletes expired codes and tokens, and apps that never connected, a few times a day. */
@ApplicationScoped
public class McpCleanup {

    private static final Logger log = Logger.getLogger(McpCleanup.class);
    private static final long FIRST = Duration.ofMinutes(5).toMillis();
    private static final long EVERY = Duration.ofHours(6).toMillis();

    @Inject
    Vertx vertx;
    @Inject
    McpOAuthStore store;
    @Inject
    McpRateLimiter limiter;
    @Inject
    McpOAuthConfig config;

    private volatile long timer = -1;

    void start(@Observes StartupEvent event) {
        if (!config.enabled()) return;
        timer = vertx.setTimer(FIRST, id -> run());
    }

    void stop(@Observes ShutdownEvent event) {
        if (timer >= 0) vertx.cancelTimer(timer);
    }

    private void run() {
        vertx.executeBlocking(() -> {
            try {
                int deleted = store.cleanup();
                limiter.forgetOld(System.currentTimeMillis());
                if (deleted > 0) log.infof("Deleted %d expired agent codes, tokens and apps", deleted);
            } catch (RuntimeException e) {
                log.warn("Cleaning up agent tokens failed; trying again later", e);
            }
            return null;
        }, false).onComplete(done -> timer = vertx.setTimer(EVERY, id -> run()));
    }
}
