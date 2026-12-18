package io.yanmastra.quarkus.mcpoauth.security;

import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.vertx.http.runtime.security.QuarkusHttpUser;
import io.quarkus.vertx.http.runtime.filters.Filters;
import io.vertx.ext.web.RoutingContext;
import io.yanmastra.quarkus.mcpoauth.McpConnection;
import io.yanmastra.quarkus.mcpoauth.McpOAuthConfig;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

/**
 * One log line per request to an MCP endpoint, in the same form and under the same category as the web requests
 * (quarkus-base LoggingRequestFilter), with the tenant and the AI app added. The MCP endpoint is not a REST resource,
 * so that filter never sees these requests.
 */
@ApplicationScoped
public class McpRequestLog {

    private static final Logger log = Logger.getLogger("io.yanmastra.quarkusBase.logging.LoggingRequestFilter");

    @Inject
    McpPaths paths;
    @Inject
    McpOAuthConfig config;

    /** A filter, not a route: it must also see requests that the login refuses before any route runs. */
    void filters(@Observes Filters filters) {
        if (!config.enabled()) return;
        filters.register(ctx -> {
            if (paths.isMcp(ctx)) {
                long start = System.nanoTime();
                ctx.addEndHandler(done -> log(ctx, start));
            }
            ctx.next();
        }, 20_000);
    }

    private static void log(RoutingContext ctx, long start) {
        String by = "Unauthenticated";
        SecurityIdentity identity = ctx.user() instanceof QuarkusHttpUser user ? user.getSecurityIdentity() : null;
        if (identity != null && !identity.isAnonymous()) {
            by = identity.getPrincipal().getName();
            McpConnection connection = McpConnection.of(identity).orElse(null);
            if (connection != null) by += "@" + connection.tenantId() + " via " + connection.clientName();
        }
        log.info(address(ctx) + "--> " + ctx.request().method() + " " + ctx.normalizedPath() + ", by:" + by
                + " <-- " + ctx.response().getStatusCode() + " in " + (System.nanoTime() - start) / 1_000_000 + "ms"
                + ", Agent:" + ctx.request().getHeader("User-Agent"));
    }

    private static String address(RoutingContext ctx) {
        String realIp = ctx.request().getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) return realIp;
        String forwardedFor = ctx.request().getHeader("X-Forwarded-For");
        if (forwardedFor != null && !forwardedFor.isBlank()) return forwardedFor;
        return ctx.request().remoteAddress() == null ? "unknown" : ctx.request().remoteAddress().host();
    }
}
