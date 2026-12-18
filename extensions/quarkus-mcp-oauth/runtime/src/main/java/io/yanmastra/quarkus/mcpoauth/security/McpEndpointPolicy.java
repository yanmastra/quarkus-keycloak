package io.yanmastra.quarkus.mcpoauth.security;

import io.quarkus.security.identity.SecurityIdentity;
import io.quarkus.vertx.http.runtime.security.HttpSecurityPolicy;
import io.smallrye.mutiny.Uni;
import io.vertx.ext.web.RoutingContext;
import io.yanmastra.quarkus.mcpoauth.McpConnection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Closes the MCP endpoint to everything that isn't a connected agent, whatever the application configures. Without
 * it, an application that turns proactive authentication off would leave the endpoint open.
 */
@ApplicationScoped
public class McpEndpointPolicy implements HttpSecurityPolicy {

    @Inject
    McpPaths paths;

    @Override
    public Uni<CheckResult> checkPermission(RoutingContext request, Uni<SecurityIdentity> identity, AuthorizationRequestContext requestContext) {
        if (!paths.isMcp(request)) return CheckResult.permit();
        return identity.map(i -> McpConnection.of(i).isPresent() ? CheckResult.PERMIT : CheckResult.DENY);
    }
}
